package com.aicctv;

import android.content.Context;
import android.content.SharedPreferences;

/** Nama-nama pengaturan yang disimpan di HP. */
final class Prefs {
    static final String GEMINI_KEY = "gemini_key";
    static final String TG_TOKEN = "tg_token";
    static final String ALLOWED_IDS = "allowed_ids";
    static final String LOKASI = "lokasi";
    static final String MODEL = "model";
    static final String CAMERA_ID = "camera_id";
    static final String ROTATION = "rotation";
    static final String SENSITIVITY = "sensitivity";
    static final String AUTOSTART = "autostart";
    static final String GUARD_ON = "guard_on";
    static final String FLASH_ON = "flash_on";
    static final String PANTAU_MIN = "pantau_min";
    static final String PANTAU_CHAT = "pantau_chat";
    static final String SOURCE = "source"; // 0 = kamera HP, 1 = kamera CCTV RTSP
    static final String RTSP_URL = "rtsp_url";

    static final String DEFAULT_MODEL = "gemini-flash-latest";
    static final String DEFAULT_LOKASI = "ruang tengah rumah";

    /** Label & ambang (% titik yang berubah) untuk sensitivitas gerakan. */
    static final String[] SENS_LABELS = {"Tinggi (gerakan kecil)", "Sedang (disarankan)", "Rendah (objek besar saja)"};
    static final int[] SENS_THRESHOLDS = {4, 8, 15};

    static final String[] SOURCES = {"Kamera HP ini", "Kamera CCTV (RTSP/ONVIF, mis. Bardi)"};

    static boolean useRtsp(SharedPreferences p) {
        return p.getInt(SOURCE, 0) == 1 && !p.getString(RTSP_URL, "").trim().isEmpty();
    }

    static final String[] ROTATIONS = {"0", "90", "180", "270"};

    private Prefs() {}

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("cctv", Context.MODE_PRIVATE);
    }

    static boolean isConfigured(SharedPreferences p) {
        return !p.getString(GEMINI_KEY, "").trim().isEmpty()
                && !p.getString(TG_TOKEN, "").trim().isEmpty()
                && !p.getString(ALLOWED_IDS, "").trim().isEmpty();
    }

    static int threshold(SharedPreferences p) {
        int i = p.getInt(SENSITIVITY, 1);
        if (i < 0 || i >= SENS_THRESHOLDS.length) i = 1;
        return SENS_THRESHOLDS[i];
    }
}
