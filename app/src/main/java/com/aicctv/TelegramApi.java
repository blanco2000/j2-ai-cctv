package com.aicctv;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;

/** Pemanggil Bot API Telegram (long polling). */
final class TelegramApi {
    private final String base;

    TelegramApi(String token) {
        base = "https://api.telegram.org/bot" + token + "/";
    }

    JSONObject call(String method, JSONObject params, int timeoutMs) throws Exception {
        String r = Http.postJson(base + method, params.toString(), null, null, timeoutMs);
        JSONObject o = new JSONObject(r);
        if (!o.optBoolean("ok")) throw new IOException("Telegram: " + o.optString("description"));
        return o;
    }

    String getMeUsername() throws Exception {
        return call("getMe", new JSONObject(), 20000).getJSONObject("result").optString("username");
    }

    JSONArray getUpdates(long offset) throws Exception {
        JSONObject p = new JSONObject();
        p.put("timeout", 25);
        if (offset > 0) p.put("offset", offset);
        p.put("allowed_updates", new JSONArray().put("message"));
        JSONArray a = call("getUpdates", p, 45000).optJSONArray("result");
        return a == null ? new JSONArray() : a;
    }

    void sendText(long chatId, String text) throws Exception {
        if (text == null || text.isEmpty()) text = "-";
        for (int i = 0; i < text.length(); i += 4000) {
            JSONObject p = new JSONObject();
            p.put("chat_id", chatId);
            p.put("text", text.substring(i, Math.min(text.length(), i + 4000)));
            call("sendMessage", p, 30000);
        }
    }

    void sendAction(long chatId, String action) {
        try {
            JSONObject p = new JSONObject();
            p.put("chat_id", chatId);
            p.put("action", action);
            call("sendChatAction", p, 15000);
        } catch (Exception ignored) {
        }
    }

    void sendPhoto(long chatId, byte[] jpeg, String caption) throws Exception {
        String b = UUID.randomUUID().toString().replace("-", "");
        ByteArrayOutputStream out = new ByteArrayOutputStream(jpeg.length + 2048);
        field(out, b, "chat_id", String.valueOf(chatId));
        if (caption != null && !caption.isEmpty()) field(out, b, "caption", caption);
        out.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"cctv.jpg\"\r\n"
                + "Content-Type: image/jpeg\r\n\r\n").getBytes("UTF-8"));
        out.write(jpeg);
        out.write(("\r\n--" + b + "--\r\n").getBytes("UTF-8"));
        String r = Http.postBytes(base + "sendPhoto", out.toByteArray(),
                "multipart/form-data; boundary=" + b, 120000);
        JSONObject o = new JSONObject(r);
        if (!o.optBoolean("ok")) throw new IOException("Telegram: " + o.optString("description"));
    }

    private static void field(ByteArrayOutputStream out, String b, String name, String value)
            throws IOException {
        out.write(("--" + b + "\r\nContent-Disposition: form-data; name=\"" + name + "\"\r\n\r\n"
                + value + "\r\n").getBytes("UTF-8"));
    }
}
