package com.dots.bridge;

import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

final class Net {
    static JSONObject request(String base, String path, String token, JSONObject body) throws Exception {
        return request(base, path, token, body, 10000);
    }

    static JSONObject request(String base, String path, String token, JSONObject body,
                              int readTimeout) throws Exception {
        URL url = new URL(base + path);
        if (!"https".equals(url.getProtocol())) throw new Exception("El servidor debe usar HTTPS");
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(readTimeout);
        connection.setRequestMethod(body == null ? "GET" : "POST");
        connection.setRequestProperty("Accept", "application/json");
        if (token != null) connection.setRequestProperty("Authorization", "Bearer " + token);
        boolean consumed = false;
        try {
            if (body != null) {
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "application/json");
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(body.toString().getBytes(StandardCharsets.UTF_8));
                }
            }
            int status = connection.getResponseCode();
            InputStream input = status < 400 ? connection.getInputStream() : connection.getErrorStream();
            String response = "";
            if (input != null) {
                try (InputStream stream = input; ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int count;
                    while ((count = stream.read(buffer)) != -1) {
                        bytes.write(buffer, 0, count);
                        if (bytes.size() > 4_000_000) throw new Exception("Respuesta demasiado grande");
                    }
                    response = bytes.toString(StandardCharsets.UTF_8.name());
                }
            }
            consumed = true;
            JSONObject parsed = response.isEmpty() ? new JSONObject() : new JSONObject(response);
            if (status < 200 || status >= 300) {
                throw new Exception("HTTP " + status + ": " + parsed.optString("detail", "Error de conexión"));
            }
            return parsed;
        } finally {
            // Closing the fully read stream returns HTTPS connections to Android's pool.
            if (!consumed) connection.disconnect();
        }
    }
}
