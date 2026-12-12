package ru.otherworld.link;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** HTTP-клиент сайта. Не зависит от Minecraft. Вызывать вне игрового потока. */
public final class ApiClient {
    private final String base;
    private final String key;

    public ApiClient(String siteUrl, String key) {
        this.base = siteUrl.replaceAll("/+$", "");
        this.key = key;
    }

    public JsonObject post(String path, JsonObject body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
        try {
            c.setRequestMethod("POST");
            c.setConnectTimeout(5000);
            c.setReadTimeout(5000);
            c.setInstanceFollowRedirects(false);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            c.setRequestProperty("User-Agent", "OtherworldLink/1.0");
            c.setRequestProperty("X-Api-Key", key);
            try (OutputStream out = c.getOutputStream()) {
                out.write(body.toString().getBytes(StandardCharsets.UTF_8));
            }
            int status = c.getResponseCode();
            if (status != 200) throw new IOException("Сайт ответил HTTP " + status + " на " + path);
            try (InputStream in = c.getInputStream()) {
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                return JsonParser.parseString(text).getAsJsonObject();
            } catch (RuntimeException e) {
                // например, вместо JSON пришла HTML-страница защиты или заглушка
                throw new IOException("Сайт вернул не JSON на " + path);
            }
        } finally {
            c.disconnect();
        }
    }
}
