package id.rtrwnet.billing;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

final class ApiClient {
    private final SharedPreferences preferences;
    private String csrfToken = "";

    ApiClient(Context context) {
        preferences = context.getSharedPreferences("rtrw_native", Context.MODE_PRIVATE);
        csrfToken = preferences.getString("csrf", "");
    }

    String getBaseUrl() {
        return preferences.getString("base_url", "");
    }

    void setBaseUrl(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.endsWith("/")) normalized = normalized.substring(0, normalized.length() - 1);
        if (!normalized.equals(getBaseUrl())) {
            preferences.edit().remove("cookie").remove("csrf").apply();
            csrfToken = "";
        }
        preferences.edit().putString("base_url", normalized).apply();
    }

    JSONObject get(String action) throws Exception {
        return request(action, null);
    }

    JSONObject post(String action, Map<String, String> fields) throws Exception {
        return request(action, fields == null ? new LinkedHashMap<String, String>() : fields);
    }

    private JSONObject request(String action, Map<String, String> fields) throws Exception {
        String base = getBaseUrl();
        if (base.isEmpty()) throw new IllegalStateException("Alamat server API belum diatur.");
        int extraQueryAt = action.indexOf('&');
        String actionName = extraQueryAt < 0 ? action : action.substring(0, extraQueryAt);
        String extraQuery = extraQueryAt < 0 ? "" : action.substring(extraQueryAt);
        URL url = new URL(base + "/api.php?action=" + URLEncoder.encode(actionName, "UTF-8") + extraQuery);
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setUseCaches(false);
        connection.setRequestProperty("Accept", "application/json");
        String cookie = preferences.getString("cookie", "");
        if (!cookie.isEmpty()) connection.setRequestProperty("Cookie", cookie);

        if (fields != null) {
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            if (!csrfToken.isEmpty()) connection.setRequestProperty("X-CSRF-Token", csrfToken);
            StringBuilder body = new StringBuilder();
            for (Map.Entry<String, String> entry : fields.entrySet()) {
                if (body.length() > 0) body.append('&');
                body.append(URLEncoder.encode(entry.getKey(), "UTF-8"));
                body.append('=');
                body.append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(), "UTF-8"));
            }
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream output = connection.getOutputStream()) {
                output.write(bytes);
            }
        }

        String setCookie = connection.getHeaderField("Set-Cookie");
        if (setCookie != null && setCookie.contains("=")) {
            String first = setCookie.split(";", 2)[0].trim();
            if (!first.isEmpty()) preferences.edit().putString("cookie", first).apply();
        }

        int status = connection.getResponseCode();
        InputStream input = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String response = readAll(input);
        connection.disconnect();
        JSONObject result = new JSONObject(response);

        if (result.has("csrf_token")) {
            csrfToken = result.optString("csrf_token", "");
            preferences.edit().putString("csrf", csrfToken).apply();
        }
        if (!"success".equals(result.optString("status"))) {
            throw new IllegalStateException(result.optString("message", "Permintaan API gagal (HTTP " + status + ")."));
        }
        return result;
    }

    private static String readAll(InputStream input) throws Exception {
        if (input == null) return "{}";
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = stream.read(buffer)) != -1) output.write(buffer, 0, count);
            return output.toString("UTF-8");
        }
    }
}
