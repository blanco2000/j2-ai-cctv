package com.aicctv;

import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Kamera tanpa layar memakai android.hardware.Camera (API lama, paling stabil di Android 6).
 * Semua operasi kamera berjalan di satu thread "cam" agar callback tidak bentrok.
 * - capture(): ambil satu foto JPEG (dipanggil dari thread lain, menunggu hasil).
 * - setGuard(): deteksi gerakan dari frame preview (kamera tetap terbuka selama aktif).
 */
@SuppressWarnings("deprecation")
final class CameraHelper {

    interface MotionListener {
        void onMotion(int percent);
    }

    private interface Result {
        void ok(byte[] jpeg);

        void fail(Exception e);
    }

    private final HandlerThread thread;
    private final Handler h;

    private Camera cam;
    private SurfaceTexture surface;
    private int openedId = -1;
    private int pw, ph;
    private boolean freshPreview;
    private boolean busy;

    // pengaturan (diakses di thread cam)
    private int cameraId = 0;
    private int rotation = 0;
    private boolean flash = false;
    private boolean guard = false;
    private int threshold = 8;
    private MotionListener listener;

    // deteksi gerakan
    private byte[] prevSample;
    private long lastCheck, warmupUntil;

    CameraHelper() {
        thread = new HandlerThread("cam");
        thread.start();
        h = new Handler(thread.getLooper());
    }

    void configure(final int camId, final int rot, final boolean useFlash) {
        h.post(() -> {
            cameraId = camId;
            rotation = rot;
            flash = useFlash;
            if (cam != null && openedId != camId && !busy) {
                release();
                if (guard) startGuardCamera();
            }
        });
    }

    void setFlash(final boolean on) {
        h.post(() -> flash = on);
    }

    void setGuard(final boolean on, final int thresholdPercent, final MotionListener l) {
        h.post(() -> {
            guard = on;
            threshold = thresholdPercent;
            listener = l;
            if (on) {
                startGuardCamera();
            } else if (cam != null && !busy) {
                release();
            }
        });
    }

    void shutdown() {
        h.post(() -> {
            guard = false;
            release();
            thread.quitSafely();
        });
    }

    /** Ambil satu foto. Memblokir sampai selesai (maks ~30 detik). */
    byte[] capture() throws Exception {
        final CountDownLatch latch = new CountDownLatch(1);
        final Object[] box = new Object[1];
        final Result res = new Result() {
            @Override
            public void ok(byte[] jpeg) {
                if (box[0] == null) box[0] = jpeg;
                latch.countDown();
            }

            @Override
            public void fail(Exception e) {
                if (box[0] == null) box[0] = e;
                latch.countDown();
            }
        };
        h.post(() -> doCapture(res));
        if (!latch.await(30, TimeUnit.SECONDS)) {
            h.post(() -> {
                busy = false;
                release();
                if (guard) startGuardCamera();
            });
            throw new Exception("kamera tidak merespons (timeout)");
        }
        if (box[0] instanceof Exception) throw (Exception) box[0];
        return (byte[]) box[0];
    }

    // ------------------------------------------------------------ thread cam

    private void startGuardCamera() {
        try {
            ensureOpen();
            attachPreviewCallback();
            LogBuffer.add("Deteksi gerakan aktif (kamera " + cameraId + ")");
        } catch (Exception e) {
            LogBuffer.add("Gagal membuka kamera untuk deteksi gerakan: " + e.getMessage());
        }
    }

    private void doCapture(final Result res) {
        try {
            ensureOpen();
            busy = true;
            Camera.Parameters p = cam.getParameters();
            p.setRotation(rotation);
            List<String> fm = p.getSupportedFlashModes();
            if (fm != null) {
                String want = flash ? Camera.Parameters.FLASH_MODE_ON : Camera.Parameters.FLASH_MODE_OFF;
                if (fm.contains(want)) p.setFlashMode(want);
            }
            cam.setParameters(p);
            // beri waktu eksposur/white balance menyesuaikan setelah kamera baru dibuka
            h.postDelayed(() -> focusAndShoot(res), freshPreview ? 1800 : 300);
        } catch (Exception e) {
            busy = false;
            release();
            res.fail(new Exception("gagal membuka kamera: " + e.getMessage()
                    + " (cek izin kamera / aplikasi lain yang memakai kamera)"));
        }
    }

    private void focusAndShoot(final Result res) {
        if (cam == null) {
            busy = false;
            res.fail(new Exception("kamera tertutup"));
            return;
        }
        final boolean[] shot = {false};
        final Runnable shoot = () -> {
            if (shot[0]) return;
            shot[0] = true;
            if (cam == null) {
                busy = false;
                res.fail(new Exception("kamera tertutup"));
                return;
            }
            try {
                cam.takePicture(null, null, (data, c) -> {
                    res.ok(data);
                    afterPicture();
                });
            } catch (Exception e) {
                res.fail(new Exception("gagal memotret: " + e.getMessage()));
                afterPicture();
            }
        };
        String mode = cam.getParameters().getFocusMode();
        if (Camera.Parameters.FOCUS_MODE_AUTO.equals(mode)
                || Camera.Parameters.FOCUS_MODE_MACRO.equals(mode)) {
            try {
                cam.autoFocus((success, c) -> shoot.run());
            } catch (Exception e) {
                shoot.run();
            }
            h.postDelayed(shoot, 3000); // cadangan jika autofocus tidak pernah selesai
        } else {
            shoot.run();
        }
    }

    private void afterPicture() {
        busy = false;
        if (guard && cam != null) {
            try {
                cam.startPreview();
                attachPreviewCallback();
                return;
            } catch (Exception e) {
                LogBuffer.add("Gagal melanjutkan preview: " + e.getMessage());
            }
        }
        release();
        if (guard) startGuardCamera();
    }

    private void ensureOpen() throws Exception {
        if (cam != null) {
            freshPreview = false;
            return;
        }
        cam = Camera.open(cameraId);
        openedId = cameraId;
        try {
            Camera.Parameters p = cam.getParameters();
            Camera.Size pic = closest(p.getSupportedPictureSizes(), 1280);
            if (pic != null) p.setPictureSize(pic.width, pic.height);
            Camera.Size pre = closest(p.getSupportedPreviewSizes(), 320);
            if (pre != null) p.setPreviewSize(pre.width, pre.height);
            p.setJpegQuality(85);
            List<String> focus = p.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_AUTO);
            }
            cam.setParameters(p);
        } catch (Exception e) {
            LogBuffer.add("Pakai pengaturan kamera bawaan: " + e.getMessage());
        }
        Camera.Size s = cam.getParameters().getPreviewSize();
        pw = s.width;
        ph = s.height;
        surface = new SurfaceTexture(10);
        cam.setPreviewTexture(surface);
        cam.startPreview();
        freshPreview = true;
    }

    /** Ukuran dengan lebar paling dekat ke target (rasio 4:3 diutamakan). */
    private static Camera.Size closest(List<Camera.Size> sizes, int targetWidth) {
        if (sizes == null || sizes.isEmpty()) return null;
        Camera.Size best = null;
        int bestScore = Integer.MAX_VALUE;
        for (Camera.Size s : sizes) {
            int score = Math.abs(s.width - targetWidth);
            if (s.width * 3 != s.height * 4) score += 200;
            if (score < bestScore) {
                bestScore = score;
                best = s;
            }
        }
        return best;
    }

    private void attachPreviewCallback() {
        if (cam == null) return;
        if (!guard) {
            cam.setPreviewCallbackWithBuffer(null);
            return;
        }
        prevSample = null;
        warmupUntil = SystemClock.elapsedRealtime() + 4000;
        cam.addCallbackBuffer(new byte[pw * ph * 3 / 2]);
        cam.setPreviewCallbackWithBuffer((data, c) -> {
            onFrame(data);
            if (cam != null) cam.addCallbackBuffer(data);
        });
    }

    private void onFrame(byte[] nv21) {
        long now = SystemClock.elapsedRealtime();
        if (busy || now < warmupUntil || now - lastCheck < 700) return;
        lastCheck = now;
        final int step = 8;
        int cols = pw / step, rows = ph / step;
        if (cols == 0 || rows == 0 || nv21.length < pw * ph) return;
        byte[] s = new byte[cols * rows];
        int i = 0;
        for (int r = 0; r < rows; r++) {
            int base = r * step * pw;
            for (int c = 0; c < cols; c++) s[i++] = nv21[base + c * step];
        }
        if (prevSample != null && prevSample.length == s.length) {
            int changed = 0;
            for (int k = 0; k < s.length; k++) {
                if (Math.abs((s[k] & 0xff) - (prevSample[k] & 0xff)) > 25) changed++;
            }
            int pct = changed * 100 / s.length;
            if (pct >= threshold && listener != null) listener.onMotion(pct);
        }
        prevSample = s;
    }

    private void release() {
        if (cam != null) {
            try {
                cam.setPreviewCallbackWithBuffer(null);
                cam.stopPreview();
            } catch (Exception ignored) {
            }
            try {
                cam.release();
            } catch (Exception ignored) {
            }
            cam = null;
            openedId = -1;
        }
        if (surface != null) {
            surface.release();
            surface = null;
        }
    }
}
