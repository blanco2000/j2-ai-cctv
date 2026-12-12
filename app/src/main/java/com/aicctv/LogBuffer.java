package com.aicctv;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedList;
import java.util.Locale;

/** Catatan aktivitas terakhir, ditampilkan di layar aplikasi. */
final class LogBuffer {
    private static final LinkedList<String> LINES = new LinkedList<>();

    private LogBuffer() {}

    static synchronized void add(String msg) {
        String t = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        LINES.addFirst("[" + t + "] " + msg);
        while (LINES.size() > 60) LINES.removeLast();
        Log.i("SmartAICCTV", msg);
    }

    static synchronized String text() {
        StringBuilder sb = new StringBuilder();
        for (String l : LINES) sb.append(l).append('\n');
        return sb.toString();
    }
}
