package com.closecells.app;

import org.json.JSONObject;
import org.json.JSONArray;
import org.json.JSONException;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Signature;
import java.util.Base64;

import javax.net.ssl.HttpsURLConnection;

final class InternetRelay {
    static final String URL_KEY = "relay-url";
    static final String ACCESS_KEY = "relay-access";
    static final String ACK_PREFIX = "relay-ack.";
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    static String normalizedUrl(String value) throws IOException {
        URL url = new URL(value);
        if (!"https".equals(url.getProtocol()) || url.getHost().isEmpty() || url.getUserInfo() != null
                || url.getQuery() != null || url.getRef() != null
                || !(url.getPath().isEmpty() || "/".equals(url.getPath()))) {
            throw new IOException("Yalnızca HTTPS servis adresini gir.");
        }
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }

    static JSONObject exchange(String origin, String token, JSONObject input)
            throws IOException, GeneralSecurityException, JSONException {
        String payload = input.toString();
        KeyPair identity = DeviceKeys.identity();
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(identity.getPrivate());
        signature.update(("CloseCells relay v1\n" + payload).getBytes(StandardCharsets.UTF_8));

        URL url = new URL(normalizedUrl(origin) + "/v1/sync");
        HttpsURLConnection connection = (HttpsURLConnection) url.openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(6000);
            connection.setReadTimeout(6000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("X-CloseCells-Key", BASE64.encodeToString(identity.getPublic().getEncoded()));
            connection.setRequestProperty("X-CloseCells-Signature", BASE64.encodeToString(signature.sign()));
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (java.io.OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int status = connection.getResponseCode();
            if (status != 200) throw new IOException("Aktarıcı HTTP " + status);
            try (InputStream in = connection.getInputStream();
                 ByteArrayOutputStream reply = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = in.read(buffer)) != -1) {
                    if (reply.size() + count > 35_000) throw new IOException("Aktarıcı yanıtı çok büyük.");
                    reply.write(buffer, 0, count);
                }
                JSONObject response = new JSONObject(new String(reply.toByteArray(), StandardCharsets.UTF_8));
                JSONArray inbox = response.getJSONArray("inbox");
                JSONArray accepted = response.getJSONArray("accepted");
                if (inbox.length() > 20 || accepted.length() > 20) throw new IOException("Geçersiz aktarıcı yanıtı.");
                return response;
            }
        } finally {
            connection.disconnect();
        }
    }
}
