package com.aicctv;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

/** Layar pengaturan. Bot sendiri berjalan di CctvService (latar belakang). */
public class MainActivity extends Activity {

    private static final int REQ_CAMERA = 7;

    private SharedPreferences prefs;
    private EditText geminiKey, tgToken, allowedIds, lokasi, model, rtspUrl;
    private ImageView preview;
    private Spinner sourceSpin, cameraSpin, rotationSpin, sensSpin;
    private CheckBox autostart;
    private TextView status, logView;
    private final Handler ui = new Handler();

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            status.setText(CctvService.running ? "● BERJALAN — bisa ditinggal, layar boleh mati"
                    : "○ BERHENTI");
            status.setTextColor(CctvService.running ? Color.rgb(22, 163, 74) : Color.rgb(220, 38, 38));
            logView.setText(LogBuffer.text());
            ui.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Prefs.get(this);

        int pad = dp(14);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);

        status = new TextView(this);
        status.setTextSize(16);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(status);

        geminiKey = field(root, "Gemini API Key", prefs.getString(Prefs.GEMINI_KEY, ""), true);
        tgToken = field(root, "Telegram Bot Token", prefs.getString(Prefs.TG_TOKEN, ""), true);
        allowedIds = field(root, "ID Telegram yang diizinkan (pisahkan koma)",
                prefs.getString(Prefs.ALLOWED_IDS, ""), false);
        allowedIds.setInputType(InputType.TYPE_CLASS_TEXT);
        lokasi = field(root, "Lokasi kamera (membantu AI menjawab)",
                prefs.getString(Prefs.LOKASI, Prefs.DEFAULT_LOKASI), false);
        model = field(root, "Model Gemini", prefs.getString(Prefs.MODEL, Prefs.DEFAULT_MODEL), false);

        sourceSpin = spinner(root, "Sumber kamera", Prefs.SOURCES, prefs.getInt(Prefs.SOURCE, 0));
        rtspUrl = field(root, "Alamat RTSP kamera CCTV (jika memakai kamera CCTV)",
                prefs.getString(Prefs.RTSP_URL, ""), false);
        rtspUrl.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        rtspUrl.setHint("rtsp://admin:PASSWORD@192.168.100.29:8554/Streaming/Channels/101");
        root.addView(button("Tes kamera CCTV", Color.rgb(37, 99, 235), v -> testRtsp()));
        preview = new ImageView(this);
        preview.setAdjustViewBounds(true);
        root.addView(preview);

        cameraSpin = spinner(root, "Kamera HP (jika memakai kamera HP)", new String[]{"Belakang", "Depan"},
                prefs.getInt(Prefs.CAMERA_ID, 0));
        rotationSpin = spinner(root, "Putar foto (derajat) — ubah jika hasil foto miring",
                Prefs.ROTATIONS, rotationIndex(prefs.getInt(Prefs.ROTATION, 0)));
        sensSpin = spinner(root, "Sensitivitas deteksi gerakan (/jaga_on)", Prefs.SENS_LABELS,
                prefs.getInt(Prefs.SENSITIVITY, 1));

        autostart = new CheckBox(this);
        autostart.setText("Nyalakan otomatis saat HP restart");
        autostart.setChecked(prefs.getBoolean(Prefs.AUTOSTART, true));
        root.addView(autostart);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(button("SIMPAN & MULAI", Color.rgb(22, 163, 74), v -> saveAndStart()), weight());
        row.addView(button("BERHENTI", Color.rgb(220, 38, 38), v -> {
            stopService(new Intent(this, CctvService.class));
        }), weight());
        root.addView(row);

        root.addView(button("Matikan optimasi baterai (agar tidak dimatikan sistem)",
                Color.rgb(37, 99, 235), v -> openBatterySettings()));

        TextView hint = new TextView(this);
        hint.setText("\nCara pakai: isi data di atas → SIMPAN & MULAI → buka bot Anda di Telegram, "
                + "tekan Start, lalu ketik pertanyaan seperti \"di sana hujan nggak?\".\n"
                + "Tidak tahu ID Telegram? Kirim pesan ke bot dulu — bot akan membalas dengan ID Anda.");
        hint.setTextSize(12);
        root.addView(hint);

        TextView logTitle = new TextView(this);
        logTitle.setText("\nCatatan aktivitas:");
        logTitle.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(logTitle);

        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        root.addView(logView);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(root);
        setContentView(scroll);

        if (prefs.getInt(Prefs.SOURCE, 0) == 0) askCameraPermission();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.post(refresher);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ui.removeCallbacks(refresher);
    }

    private void saveAndStart() {
        int rotation = Integer.parseInt(Prefs.ROTATIONS[rotationSpin.getSelectedItemPosition()]);
        prefs.edit()
                .putString(Prefs.GEMINI_KEY, geminiKey.getText().toString().trim())
                .putString(Prefs.TG_TOKEN, tgToken.getText().toString().trim())
                .putString(Prefs.ALLOWED_IDS, allowedIds.getText().toString().trim())
                .putString(Prefs.LOKASI, lokasi.getText().toString().trim())
                .putString(Prefs.MODEL, model.getText().toString().trim())
                .putInt(Prefs.SOURCE, sourceSpin.getSelectedItemPosition())
                .putString(Prefs.RTSP_URL, rtspUrl.getText().toString().trim())
                .putInt(Prefs.CAMERA_ID, cameraSpin.getSelectedItemPosition())
                .putInt(Prefs.ROTATION, rotation)
                .putInt(Prefs.SENSITIVITY, sensSpin.getSelectedItemPosition())
                .putBoolean(Prefs.AUTOSTART, autostart.isChecked())
                .apply();

        if (!Prefs.isConfigured(prefs)) {
            toast("Isi Gemini API Key, Bot Token, dan ID Telegram dulu.");
            return;
        }
        if (sourceSpin.getSelectedItemPosition() == 1 && rtspUrl.getText().toString().trim().isEmpty()) {
            toast("Isi alamat RTSP kamera CCTV dulu.");
            return;
        }
        if (sourceSpin.getSelectedItemPosition() == 0 && !hasCameraPermission()) {
            askCameraPermission();
            toast("Izinkan akses kamera dulu, lalu tekan SIMPAN & MULAI lagi.");
            return;
        }
        // restart agar pengaturan baru dipakai
        stopService(new Intent(this, CctvService.class));
        ui.postDelayed(() -> startService(new Intent(this, CctvService.class)), 800);
        toast("CCTV dimulai. Cek Telegram Anda.");
    }

    private void testRtsp() {
        final String url = rtspUrl.getText().toString().trim();
        if (url.isEmpty()) {
            toast("Isi alamat RTSP dulu.");
            return;
        }
        toast("Mengambil gambar dari kamera CCTV…");
        new Thread(() -> {
            try {
                long t0 = System.currentTimeMillis();
                byte[] jpeg = RtspSnapshot.grab(url, 20_000);
                final Bitmap bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
                final String msg = "Berhasil! " + (jpeg.length / 1024) + " KB, "
                        + ((System.currentTimeMillis() - t0) / 100) / 10.0 + " detik";
                LogBuffer.add("Tes kamera CCTV: " + msg);
                runOnUiThread(() -> {
                    preview.setImageBitmap(bmp);
                    toast(msg);
                });
            } catch (Exception e) {
                LogBuffer.add("Tes kamera CCTV gagal: " + e.getMessage());
                runOnUiThread(() -> toast("Gagal: " + e.getMessage()));
            }
        }).start();
    }

    private boolean hasCameraPermission() {
        return Build.VERSION.SDK_INT < 23
                || checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void askCameraPermission() {
        if (!hasCameraPermission() && Build.VERSION.SDK_INT >= 23) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, REQ_CAMERA);
        }
    }

    private void openBatterySettings() {
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
            } else {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
            toast("Cari \"Smart AI CCTV\" lalu pilih \"Jangan optimalkan\".");
        } catch (Exception e) {
            toast("Buka Pengaturan > Baterai secara manual.");
        }
    }

    // ------------------------------------------------------------------ bantuan UI

    private EditText field(LinearLayout root, String label, String value, boolean secret) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setPadding(0, dp(8), 0, 0);
        root.addView(l);
        EditText e = new EditText(this);
        e.setSingleLine(true);
        e.setText(value);
        e.setInputType(secret
                ? InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                : InputType.TYPE_CLASS_TEXT);
        root.addView(e);
        return e;
    }

    private Spinner spinner(LinearLayout root, String label, String[] items, int selected) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setPadding(0, dp(8), 0, 0);
        root.addView(l);
        Spinner s = new Spinner(this);
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, items);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(a);
        if (selected >= 0 && selected < items.length) s.setSelection(selected);
        root.addView(s);
        return s;
    }

    private Button button(String text, int color, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(color);
        b.setOnClickListener(l);
        return b;
    }

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        p.setMargins(dp(4), dp(10), dp(4), dp(6));
        return p;
    }

    private static int rotationIndex(int deg) {
        for (int i = 0; i < Prefs.ROTATIONS.length; i++) {
            if (Prefs.ROTATIONS[i].equals(String.valueOf(deg))) return i;
        }
        return 0;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }
}
