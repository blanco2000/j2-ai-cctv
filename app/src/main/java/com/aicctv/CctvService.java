package com.aicctv;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.IBinder;
import android.os.PowerManager;
import android.os.SystemClock;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Service latar depan: mendengarkan perintah Telegram, memotret, bertanya ke Gemini,
 * dan mengirim balik hasilnya. Tetap jalan walau layar mati.
 */
public class CctvService extends Service {

    static volatile boolean running = false;

    private static final int NOTIF_ID = 1;
    private static final int HISTORY_TURNS = 6;
    private static final long MOTION_COOLDOWN_MS = 60_000;

    private static final String PROMPT_KONDISI = "Jelaskan kondisi di foto ini: ada orang atau tidak (berapa, "
            + "sedang apa), lampu menyala/mati, pintu/jendela terbuka atau tertutup, hewan peliharaan, "
            + "dan apakah ada yang tidak biasa (barang berantakan, asap, air, dll).";
    private static final String PROMPT_RUTIN = "Laporan rutin: jelaskan singkat kondisi saat ini "
            + "(ada orang atau tidak, lampu, pintu/jendela, hal tidak biasa).";
    private static final String PROMPT_GERAKAN = "Kamera mendeteksi gerakan. Periksa apakah ada MANUSIA di foto. "
            + "Jika hanya hewan peliharaan, serangga, gorden/kipas bergerak, bayangan, perubahan cahaya, "
            + "atau kamera berganti mode siang/malam, balas persis dengan satu kata: ABAIKAN. "
            + "Jika ada manusia, jelaskan singkat apa yang terlihat (maksimal 2 kalimat).";

    private static final String HELP = "🤖 CCTV AI J2 Prime siap!\n\n"
            + "Ketik pertanyaan apa saja, misalnya:\n"
            + "• ada orang di ruang tengah?\n"
            + "• lampunya masih nyala?\n"
            + "• kucingnya lagi ngapain?\n"
            + "Saya akan memotret dulu, lalu menjawab dari foto itu.\n\n"
            + "/foto – foto + penjelasan kondisi\n"
            + "/fotosaja – foto tanpa AI (hemat kuota)\n"
            + "/pantau 30 – laporan otomatis tiap 30 menit\n"
            + "/stop – hentikan laporan otomatis\n"
            + "/jaga_on – kirim peringatan jika ada orang bergerak (cocok saat rumah kosong)\n"
            + "/jaga_off – matikan deteksi gerakan\n"
            + "/flash_on, /flash_off – pakai flash saat memotret (malam)\n"
            + "/status – baterai, suhu, & status fitur\n"
            + "/reset – lupakan riwayat obrolan";

    private SharedPreferences prefs;
    private TelegramApi tg;
    private CameraHelper camera;
    private final ExecutorService jobs = Executors.newSingleThreadExecutor();
    private Thread poller;
    private volatile boolean stopping;

    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;

    private String geminiKey, model, lokasi, rtspUrl;
    private boolean useRtsp;
    private volatile Thread rtspGuard;
    private final Set<Long> allowed = new HashSet<>();
    private final Map<Long, LinkedList<String[]>> history = new HashMap<>();

    private long nextPantau = 0;
    private volatile long lastMotionAlert = 0;
    private final AtomicBoolean motionJobPending = new AtomicBoolean(false);
    private final long startedAt = SystemClock.elapsedRealtime();

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (running) return START_STICKY;
        prefs = Prefs.get(this);
        if (!Prefs.isConfigured(prefs)) {
            LogBuffer.add("Pengaturan belum lengkap. Service berhenti.");
            stopSelf();
            return START_NOT_STICKY;
        }
        running = true;
        stopping = false;
        loadConfig();
        startForeground(NOTIF_ID, buildNotification("Menunggu perintah Telegram…"));

        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartAICCTV:service");
        wakeLock.acquire();
        WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        if (wm != null) {
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "SmartAICCTV:wifi");
            wifiLock.acquire();
        }

        camera = new CameraHelper();
        camera.configure(prefs.getInt(Prefs.CAMERA_ID, 0), prefs.getInt(Prefs.ROTATION, 0),
                prefs.getBoolean(Prefs.FLASH_ON, false));
        if (prefs.getBoolean(Prefs.GUARD_ON, false)) setGuard(true);
        if (prefs.getInt(Prefs.PANTAU_MIN, 0) > 0) nextPantau = System.currentTimeMillis() + 60_000;

        poller = new Thread(this::pollLoop, "telegram");
        poller.start();
        LogBuffer.add("Service CCTV dimulai. Sumber: " + (useRtsp ? "kamera CCTV (RTSP)" : "kamera HP"));
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopping = true;
        running = false;
        if (poller != null) poller.interrupt();
        jobs.shutdownNow();
        stopRtspGuard();
        if (camera != null) camera.shutdown();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
        LogBuffer.add("Service CCTV dihentikan.");
        super.onDestroy();
    }

    private void loadConfig() {
        geminiKey = prefs.getString(Prefs.GEMINI_KEY, "").trim();
        model = prefs.getString(Prefs.MODEL, Prefs.DEFAULT_MODEL).trim();
        if (model.isEmpty()) model = Prefs.DEFAULT_MODEL;
        lokasi = prefs.getString(Prefs.LOKASI, Prefs.DEFAULT_LOKASI).trim();
        useRtsp = Prefs.useRtsp(prefs);
        rtspUrl = prefs.getString(Prefs.RTSP_URL, "").trim();
        if (lokasi.isEmpty()) lokasi = Prefs.DEFAULT_LOKASI;
        allowed.clear();
        for (String s : prefs.getString(Prefs.ALLOWED_IDS, "").split("[,;\\s]+")) {
            try {
                if (!s.isEmpty()) allowed.add(Long.parseLong(s.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        tg = new TelegramApi(prefs.getString(Prefs.TG_TOKEN, "").trim());
    }

    private Notification buildNotification(String text) {
        PendingIntent pi = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), 0);
        return new Notification.Builder(this)
                .setContentTitle("Smart AI CCTV aktif")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setOngoing(true)
                .setContentIntent(pi)
                .build();
    }

    // ------------------------------------------------------------------ Telegram

    private void pollLoop() {
        long offset = 0;
        boolean greeted = false;
        while (!stopping) {
            try {
                if (!greeted) {
                    String name = tg.getMeUsername();
                    LogBuffer.add("Terhubung ke bot @" + name);
                    for (long id : allowed) {
                        try {
                            tg.sendText(id, "✅ CCTV J2 Prime online. Ketik /help untuk bantuan.");
                        } catch (Exception e) {
                            LogBuffer.add("Tidak bisa kirim ke " + id + " (sudah tekan Start di bot?)");
                        }
                    }
                    greeted = true;
                }
                JSONArray ups = tg.getUpdates(offset);
                for (int i = 0; i < ups.length(); i++) {
                    JSONObject u = ups.getJSONObject(i);
                    offset = u.getLong("update_id") + 1;
                    JSONObject m = u.optJSONObject("message");
                    if (m != null) {
                        try {
                            handle(m);
                        } catch (Exception e) {
                            LogBuffer.add("Error pesan: " + e.getMessage());
                        }
                    }
                }
                checkPantau();
            } catch (Exception e) {
                if (stopping) break;
                LogBuffer.add("Koneksi bermasalah, coba lagi 10 dtk: " + e.getMessage());
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }
    }

    private void handle(JSONObject m) throws Exception {
        long chatId = m.getJSONObject("chat").getLong("id");
        JSONObject from = m.optJSONObject("from");
        long userId = from == null ? 0 : from.optLong("id");
        String text = m.optString("text", "").trim();

        if (!allowed.contains(userId)) {
            LogBuffer.add("Ditolak: user " + userId);
            tg.sendText(chatId, "Maaf, bot ini pribadi. (ID Anda: " + userId + ")");
            return;
        }
        if (text.isEmpty()) {
            tg.sendText(chatId, "Kirim pesan teks ya, misalnya: \"ada orang di rumah?\"");
            return;
        }
        LogBuffer.add("Pesan: " + (text.length() > 60 ? text.substring(0, 60) + "…" : text));

        String[] words = text.split("\\s+");
        String cmd = words[0].toLowerCase(Locale.US);
        int at = cmd.indexOf('@');
        if (at > 0) cmd = cmd.substring(0, at);

        switch (cmd) {
            case "/start":
            case "/help":
                tg.sendText(chatId, HELP);
                break;
            case "/foto":
            case "/cek":
                photoJob(chatId, PROMPT_KONDISI, true, true);
                break;
            case "/fotosaja":
                photoJob(chatId, "", false, false);
                break;
            case "/pantau": {
                int menit = 30;
                if (words.length > 1) {
                    try {
                        menit = Integer.parseInt(words[1]);
                    } catch (NumberFormatException ignored) {
                    }
                }
                menit = Math.max(5, menit);
                prefs.edit().putInt(Prefs.PANTAU_MIN, menit).putLong(Prefs.PANTAU_CHAT, chatId).apply();
                nextPantau = System.currentTimeMillis();
                tg.sendText(chatId, "✅ Laporan otomatis tiap " + menit + " menit. Ketik /stop untuk berhenti.");
                break;
            }
            case "/stop":
                prefs.edit().putInt(Prefs.PANTAU_MIN, 0).apply();
                tg.sendText(chatId, "⏹️ Laporan otomatis dihentikan.");
                break;
            case "/jaga_on":
                setGuard(true);
                tg.sendText(chatId, "🛡️ Deteksi gerakan AKTIF. Saya kirim peringatan kalau ada orang terlihat.\n"
                        + (useRtsp ? "Kamera CCTV dicek kira-kira tiap 10 detik."
                                   : "Catatan: kamera HP terus menyala, HP bisa lebih hangat."));
                break;
            case "/jaga_off":
                setGuard(false);
                tg.sendText(chatId, "Deteksi gerakan dimatikan.");
                break;
            case "/flash_on":
            case "/flash_off": {
                boolean on = cmd.equals("/flash_on");
                if (useRtsp) {
                    tg.sendText(chatId, "Flash hanya untuk kamera HP. Kamera CCTV memakai lampu inframerahnya sendiri saat gelap.");
                    break;
                }
                prefs.edit().putBoolean(Prefs.FLASH_ON, on).apply();
                camera.setFlash(on);
                tg.sendText(chatId, on ? "🔦 Flash dipakai saat memotret." : "Flash tidak dipakai.");
                break;
            }
            case "/status":
                tg.sendText(chatId, statusText());
                break;
            case "/reset":
                jobs.submit(() -> history.remove(chatId));
                tg.sendText(chatId, "🧹 Riwayat obrolan dihapus.");
                break;
            default:
                photoJob(chatId, text, true, true);
        }
    }

    private void checkPantau() {
        int menit = prefs.getInt(Prefs.PANTAU_MIN, 0);
        if (menit <= 0) return;
        long now = System.currentTimeMillis();
        if (now < nextPantau) return;
        nextPantau = now + menit * 60_000L;
        long chat = prefs.getLong(Prefs.PANTAU_CHAT, 0);
        if (chat == 0 && !allowed.isEmpty()) chat = allowed.iterator().next();
        if (chat != 0) photoJob(chat, PROMPT_RUTIN, true, false);
    }

    // ------------------------------------------------------------------ pekerjaan foto

    private void photoJob(final long chatId, final String question, final boolean useAi,
                          final boolean remember) {
        jobs.submit(() -> {
            tg.sendAction(chatId, "upload_photo");
            byte[] jpeg;
            try {
                jpeg = capture();
            } catch (Exception e) {
                LogBuffer.add("Gagal foto: " + e.getMessage());
                safeText(chatId, "📷 Gagal mengambil foto: " + e.getMessage());
                return;
            }
            LogBuffer.add("Foto diambil (" + (jpeg.length / 1024) + " KB)");
            String stamp = new SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.US).format(new Date());
            if (!useAi) {
                safePhoto(chatId, jpeg, "📷 " + stamp, null);
                return;
            }
            tg.sendAction(chatId, "typing");
            String answer;
            try {
                answer = askAi(chatId, jpeg, question, remember);
            } catch (Exception e) {
                LogBuffer.add("Gemini gagal: " + e.getMessage());
                answer = "⚠️ Foto berhasil, tapi AI gagal menjawab: " + e.getMessage();
            }
            safePhoto(chatId, jpeg, "📷 " + stamp, answer);
        });
    }

    private String askAi(long chatId, byte[] jpeg, String question, boolean remember) throws Exception {
        String waktu = new SimpleDateFormat("EEEE, dd MMMM yyyy 'pukul' HH:mm", new Locale("id", "ID"))
                .format(new Date());
        String system = "Kamu adalah asisten CCTV pintar. Kamera terpasang di: " + lokasi + ". "
                + "Foto diambil " + waktu + ". "
                + (useRtsp ? "Foto berasal dari kamera CCTV; saat gelap gambarnya bisa hitam-putih karena "
                        + "memakai lampu inframerah, itu normal. " : "")
                + "Kalau ditanya hal di luar ruangan (misalnya cuaca atau hujan), jawab hanya sejauh terlihat "
                + "dari jendela/pintu di foto, atau katakan tidak terlihat dari kamera ini. "
                + "Jawab dalam Bahasa Indonesia yang santai, singkat dan jelas, "
                + "HANYA berdasarkan foto terbaru yang dilampirkan (riwayat obrolan hanya untuk konteks). "
                + "Jika foto gelap, buram, atau kamu tidak yakin (misalnya gerimis tipis yang sulit terlihat), "
                + "katakan terus terang. Jangan mengarang hal yang tidak terlihat di foto.";
        LinkedList<String[]> h = history.get(chatId);
        List<String[]> past = remember && h != null ? new ArrayList<>(h) : new ArrayList<String[]>();
        String answer = GeminiApi.ask(geminiKey, model, system, past, jpeg, question);
        if (remember) {
            if (h == null) {
                h = new LinkedList<>();
                history.put(chatId, h);
            }
            h.add(new String[]{question, answer});
            while (h.size() > HISTORY_TURNS) h.removeFirst();
        }
        return answer;
    }

    private void safeText(long chatId, String text) {
        try {
            tg.sendText(chatId, text);
        } catch (Exception e) {
            LogBuffer.add("Gagal kirim pesan: " + e.getMessage());
        }
    }

    private void safePhoto(long chatId, byte[] jpeg, String header, String answer) {
        try {
            String caption = answer == null ? header : header + "\n" + answer;
            if (caption.length() <= 1024) {
                tg.sendPhoto(chatId, jpeg, caption);
            } else {
                tg.sendPhoto(chatId, jpeg, header);
                tg.sendText(chatId, answer);
            }
        } catch (Exception e) {
            LogBuffer.add("Gagal kirim foto: " + e.getMessage());
            if (answer != null) safeText(chatId, answer);
        }
    }

    // ------------------------------------------------------------------ deteksi gerakan

    private void setGuard(boolean on) {
        prefs.edit().putBoolean(Prefs.GUARD_ON, on).apply();
        if (useRtsp) {
            if (on) startRtspGuard();
            else stopRtspGuard();
        } else {
            camera.setGuard(on, Prefs.threshold(prefs), on ? this::onMotion : null);
        }
    }

    /** Ambil foto dari sumber yang dipilih. */
    private byte[] capture() throws Exception {
        if (useRtsp) return RtspSnapshot.grab(rtspUrl, 20_000);
        return camera.capture();
    }

    /** Deteksi gerakan untuk kamera CCTV: bandingkan gambar sub-stream tiap ~10 detik. */
    private void startRtspGuard() {
        stopRtspGuard();
        final String sub = RtspSnapshot.subStream(rtspUrl);
        final int threshold = Prefs.threshold(prefs);
        Thread t = new Thread(() -> {
            int[] prev = null;
            int fails = 0;
            while (!stopping && rtspGuard == Thread.currentThread()) {
                try {
                    int[] cur = Thumb.luma(RtspSnapshot.grab(sub, 15_000));
                    fails = 0;
                    if (prev != null) {
                        int pct = Thumb.diffPercent(prev, cur);
                        if (pct >= threshold) onMotion(pct);
                    }
                    prev = cur;
                } catch (Exception e) {
                    if (++fails == 1 || fails % 30 == 0) LogBuffer.add("Cek gerakan CCTV gagal: " + e.getMessage());
                }
                try {
                    Thread.sleep(10_000);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }, "rtsp-guard");
        rtspGuard = t;
        t.start();
        LogBuffer.add("Deteksi gerakan kamera CCTV aktif.");
    }

    private void stopRtspGuard() {
        Thread t = rtspGuard;
        rtspGuard = null;
        if (t != null) t.interrupt();
    }

    /** Dipanggil dari thread kamera. */
    private void onMotion(final int pct) {
        long now = System.currentTimeMillis();
        if (now - lastMotionAlert < MOTION_COOLDOWN_MS) return;
        if (!motionJobPending.compareAndSet(false, true)) return;
        lastMotionAlert = now;
        LogBuffer.add("Gerakan terdeteksi (" + pct + "%), cek dengan AI…");
        jobs.submit(() -> {
            try {
                byte[] jpeg = capture();
                String answer = askAi(0, jpeg, PROMPT_GERAKAN, false);
                if (answer.toUpperCase(Locale.US).startsWith("ABAIKAN")) {
                    LogBuffer.add("AI: bukan orang/kendaraan, diabaikan.");
                    return;
                }
                String stamp = new SimpleDateFormat("dd-MM-yyyy HH:mm", Locale.US).format(new Date());
                for (long id : allowed) safePhoto(id, jpeg, "🚨 Gerakan terdeteksi " + stamp, answer);
            } catch (Exception e) {
                LogBuffer.add("Cek gerakan gagal: " + e.getMessage());
            } finally {
                motionJobPending.set(false);
            }
        });
    }

    // ------------------------------------------------------------------ status

    private String statusText() {
        Intent b = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        String bat = "tidak diketahui";
        if (b != null) {
            int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
            int temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0);
            int plugged = b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
            bat = (level * 100 / Math.max(scale, 1)) + "%, suhu " + (temp / 10.0) + "°C, "
                    + (plugged != 0 ? "sedang dicas" : "TIDAK dicas");
            if (temp >= 450) bat += "\n⚠️ Baterai panas! Taruh HP di tempat teduh/berventilasi.";
        }
        long up = (SystemClock.elapsedRealtime() - startedAt) / 60000;
        int pantauMin = prefs.getInt(Prefs.PANTAU_MIN, 0);
        return "📊 Status CCTV\n"
                + "Baterai: " + bat + "\n"
                + "Aktif sejak: " + (up / 60) + " jam " + (up % 60) + " menit\n"
                + "Deteksi gerakan: " + (prefs.getBoolean(Prefs.GUARD_ON, false) ? "AKTIF" : "mati") + "\n"
                + "Laporan otomatis: " + (pantauMin > 0 ? "tiap " + pantauMin + " menit" : "mati") + "\n"
                + "Flash: " + (prefs.getBoolean(Prefs.FLASH_ON, false) ? "dipakai" : "tidak") + "\n"
                + "Sumber kamera: " + (useRtsp ? "kamera CCTV (RTSP)" : "kamera HP") + "\n"
                + "Model AI: " + model + "\n"
                + "Lokasi: " + lokasi;
    }
}
