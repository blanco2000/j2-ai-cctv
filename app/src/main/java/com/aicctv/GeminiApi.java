package com.aicctv;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/** Mengirim foto + pertanyaan ke Gemini (REST generateContent). */
final class GeminiApi {
    private GeminiApi() {}

    /**
     * @param history pasangan {pertanyaan, jawaban} sebelumnya (teks saja), boleh kosong
     */
    static String ask(String apiKey, String model, String systemPrompt, List<String[]> history,
                      byte[] jpeg, String question) throws Exception {
        JSONArray contents = new JSONArray();
        if (history != null) {
            for (String[] qa : history) {
                contents.put(textTurn("user", qa[0]));
                contents.put(textTurn("model", qa[1]));
            }
        }
        JSONObject image = new JSONObject().put("inline_data", new JSONObject()
                .put("mime_type", "image/jpeg")
                .put("data", Base64.encodeToString(jpeg, Base64.NO_WRAP)));
        JSONArray parts = new JSONArray()
                .put(image)
                .put(new JSONObject().put("text", "(Foto terbaru dari kamera) " + question));
        contents.put(new JSONObject().put("role", "user").put("parts", parts));

        JSONObject body = new JSONObject()
                .put("system_instruction", new JSONObject().put("parts",
                        new JSONArray().put(new JSONObject().put("text", systemPrompt))))
                .put("contents", contents);

        String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                + model.trim() + ":generateContent";
        String r = Http.postJson(url, body.toString(), "x-goog-api-key", apiKey.trim(), 120000);

        JSONObject o = new JSONObject(r);
        JSONArray cands = o.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) {
            JSONObject fb = o.optJSONObject("promptFeedback");
            return "(AI tidak memberi jawaban" + (fb != null ? ": " + fb.optString("blockReason") : "") + ")";
        }
        JSONObject content = cands.getJSONObject(0).optJSONObject("content");
        JSONArray ps = content == null ? null : content.optJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        if (ps != null) {
            for (int i = 0; i < ps.length(); i++) {
                JSONObject p = ps.getJSONObject(i);
                if (p.optBoolean("thought")) continue;
                sb.append(p.optString("text", ""));
            }
        }
        String ans = sb.toString().trim();
        return ans.isEmpty() ? "(AI tidak memberi jawaban)" : ans;
    }

    private static JSONObject textTurn(String role, String text) throws Exception {
        return new JSONObject().put("role", role)
                .put("parts", new JSONArray().put(new JSONObject().put("text", text)));
    }
}
