package com.aicctv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Helper HTTP sederhana tanpa library tambahan. */
final class Http {
    private Http() {}

    static String postJson(String url, String json, String headerName, String headerValue,
                           int readTimeoutMs) throws IOException {
        byte[] body = json.getBytes("UTF-8");
        HttpURLConnection c = open(url, readTimeoutMs);
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        if (headerName != null) c.setRequestProperty(headerName, headerValue);
        return send(c, body);
    }

    static String postBytes(String url, byte[] body, String contentType, int readTimeoutMs)
            throws IOException {
        HttpURLConnection c = open(url, readTimeoutMs);
        c.setRequestProperty("Content-Type", contentType);
        return send(c, body);
    }

    private static HttpURLConnection open(String url, int readTimeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(readTimeoutMs);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("User-Agent", "SmartAICCTV-J2");
        return c;
    }

    private static String send(HttpURLConnection c, byte[] body) throws IOException {
        try {
            c.setFixedLengthStreamingMode(body.length);
            OutputStream os = c.getOutputStream();
            os.write(body);
            os.close();
            int code = c.getResponseCode();
            InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String text = is == null ? "" : new String(readAll(is), "UTF-8");
            if (code >= 400) {
                if (text.length() > 400) text = text.substring(0, 400);
                throw new IOException("HTTP " + code + ": " + text);
            }
            return text;
        } finally {
            c.disconnect();
        }
    }

    static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) out.write(buf, 0, n);
        is.close();
        return out.toByteArray();
    }
}
