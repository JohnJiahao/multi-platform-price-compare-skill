package com.personal.travelcompare;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Shared native HTTP client for calling DeepSeek (deepseek-flash / deepseek-chat),
 * Zhipu (glm-4v-flash / glm-4-flash), or Aliyun DashScope (qwen-vl-max / qwen-plus)
 * directly from Java background threads (even while MainActivity is in the background).
 */
public class AiHttpClient {

    public static String callVisionOrText(SharedPreferences prefs, String systemPrompt,
                                          String userPrompt, String imageDataUrl,
                                          String imageDetail) throws Exception {
        String provider = prefs.getString("ai_provider", "deepseek");
        String apiKey = prefs.getString("ai_key", "").trim();
        if (apiKey.isEmpty()) {
            throw new Exception("请先在「密钥与安全」页填入 DeepSeek / 智谱 / 百炼 API Key");
        }

        String urlStr;
        JSONObject payload = new JSONObject();
        boolean hasImage = imageDataUrl != null && !imageDataUrl.isEmpty();

        if ("zhipu".equals(provider)) {
            urlStr = "https://open.bigmodel.cn/api/paas/v4/chat/completions";
            payload.put("model", hasImage ? "glm-4v-flash" : "glm-4-flash");
            JSONArray msgs = new JSONArray();
            if (hasImage) {
                JSONObject userMsg = new JSONObject();
                userMsg.put("role", "user");
                JSONArray content = new JSONArray();
                JSONObject imgPart = new JSONObject();
                imgPart.put("type", "image_url");
                imgPart.put("image_url", new JSONObject().put("url", imageDataUrl));
                content.put(imgPart);
                JSONObject txtPart = new JSONObject();
                txtPart.put("type", "text");
                txtPart.put("text", systemPrompt + "\n\n" + userPrompt);
                content.put(txtPart);
                userMsg.put("content", content);
                msgs.put(userMsg);
            } else {
                msgs.put(new JSONObject().put("role", "system").put("content", systemPrompt));
                msgs.put(new JSONObject().put("role", "user").put("content", userPrompt));
            }
            payload.put("messages", msgs);
            payload.put("temperature", 0.2);
        } else if ("qwen".equals(provider)) {
            urlStr = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions";
            payload.put("model", hasImage ? "qwen-vl-max" : "qwen-plus");
            JSONArray msgs = new JSONArray();
            if (hasImage) {
                JSONObject userMsg = new JSONObject();
                userMsg.put("role", "user");
                JSONArray content = new JSONArray();
                content.put(new JSONObject().put("type", "image_url")
                        .put("image_url", new JSONObject().put("url", imageDataUrl)));
                content.put(new JSONObject().put("type", "text")
                        .put("text", systemPrompt + "\n\n" + userPrompt));
                userMsg.put("content", content);
                msgs.put(userMsg);
            } else {
                msgs.put(new JSONObject().put("role", "system").put("content", systemPrompt));
                msgs.put(new JSONObject().put("role", "user").put("content", userPrompt));
            }
            payload.put("messages", msgs);
            payload.put("temperature", 0.2);
        } else {
            // Default: DeepSeek Official (deepseek-flash supports native vision!)
            urlStr = "https://api.deepseek.com/chat/completions";
            payload.put("model", hasImage ? "deepseek-flash" : "deepseek-chat");
            JSONArray msgs = new JSONArray();
            if (hasImage) {
                JSONObject userMsg = new JSONObject();
                userMsg.put("role", "user");
                JSONArray content = new JSONArray();
                content.put(new JSONObject().put("type", "text")
                        .put("text", systemPrompt + "\n\n" + userPrompt));
                JSONObject imgObj = new JSONObject().put("url", imageDataUrl);
                if (imageDetail != null && !imageDetail.isEmpty()) {
                    imgObj.put("detail", imageDetail);
                }
                content.put(new JSONObject().put("type", "image_url").put("image_url", imgObj));
                userMsg.put("content", content);
                msgs.put(userMsg);
            } else {
                msgs.put(new JSONObject().put("role", "system").put("content", systemPrompt));
                msgs.put(new JSONObject().put("role", "user").put("content", userPrompt));
            }
            payload.put("messages", msgs);
            payload.put("temperature", 0.2);
        }

        HttpURLConnection conn = null;
        try {
            URL url = new URL(urlStr);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(70000);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);
            conn.setDoOutput(true);

            byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(bytes);
            }

            int status = conn.getResponseCode();
            InputStream is = (status >= 200 && status < 400) ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        sb.append(line).append('\n');
                    }
                }
            }
            JSONObject resp = new JSONObject(sb.toString());
            if (status >= 400 || resp.has("error")) {
                JSONObject err = resp.optJSONObject("error");
                String msg = err != null ? err.optString("message", sb.toString()) : sb.toString();
                throw new Exception("API 错误(" + status + "): " + msg);
            }
            JSONArray choices = resp.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                throw new Exception("AI 未返回结果");
            }
            return choices.getJSONObject(0).getJSONObject("message").optString("content", "");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static JSONObject extractFirstJsonObject(String text) {
        if (text == null) return null;
        String cleaned = text.replace("```json", "").replace("```JSON", "").replace("```", "").trim();
        int first = cleaned.indexOf('{');
        int last = cleaned.lastIndexOf('}');
        if (first >= 0 && last > first) {
            try {
                return new JSONObject(cleaned.substring(first, last + 1));
            } catch (Exception ignored) {
            }
        }
        return null;
    }
}
