package com.aicctv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

/** Gambar mini abu-abu (64x48) untuk membandingkan dua foto (deteksi gerakan). */
final class Thumb {
    static final int W = 64, H = 48;

    private Thumb() {}

    static int[] luma(byte[] jpeg) throws Exception {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
        int sample = 1;
        while (o.outWidth / (sample * 2) >= W * 2) sample *= 2;
        o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        Bitmap b = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, o);
        if (b == null) throw new Exception("gambar tidak bisa dibaca");
        Bitmap s = Bitmap.createScaledBitmap(b, W, H, true);
        int[] px = new int[W * H];
        s.getPixels(px, 0, W, 0, 0, W, H);
        if (s != b) s.recycle();
        b.recycle();
        int[] y = new int[px.length];
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            y[i] = (((c >> 16) & 0xff) * 3 + ((c >> 8) & 0xff) * 6 + (c & 0xff)) / 10;
        }
        return y;
    }

    /** Persentase titik yang berubah cukup jauh. */
    static int diffPercent(int[] a, int[] b) {
        int changed = 0;
        for (int i = 0; i < a.length; i++) if (Math.abs(a[i] - b[i]) > 25) changed++;
        return changed * 100 / a.length;
    }
}
