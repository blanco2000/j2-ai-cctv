package com.aicctv;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** Menyalakan CCTV otomatis setelah HP restart (jika opsi dicentang). */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        SharedPreferences p = Prefs.get(context);
        if (p.getBoolean(Prefs.AUTOSTART, true) && Prefs.isConfigured(p)) {
            context.startService(new Intent(context, CctvService.class));
        }
    }
}
