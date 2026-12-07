package com.closecells.app;

import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;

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
    static final String ENABLED_KEY = "relay-enabled";
    static final String P2P_ONLY_KEY = "p2p-only";
    static final String DEFAULT_ORIGIN = "https://closecells-api.omrk1417.workers.dev";
    static final String ERROR_KEY = "relay-last-error";
    static final String LAST_SUCCESS_KEY = "relay-last-success";

    static String origin(SharedPreferences state) {
        String origin = state.getString(URL_KEY, "");
        return origin.isEmpty() ? DEFAULT_ORIGIN : origin;
    }

    static boolean p2pOnly(SharedPreferences state) {
        return state.getBoolean(P2P_ONLY_KEY, false);
    }

    static boolean enabled(SharedPreferences state) {
        return !p2pOnly(state) && state.getBoolean(ENABLED_KEY, true);
    }

    static void enableHybrid(SharedPreferences state) {
        if (enabled(state)) return;
        state.edit().remove(P2P_ONLY_KEY).putBoolean(ENABLED_KEY, true)
                .remove(LAST_SUCCESS_KEY).remove(ERROR_KEY).apply();
    }

    static boolean restoreHybridAfterDisconnect(SharedPreferences state, boolean manualOpen) {
        if (manualOpen || !p2pOnly(state)) return false;
        enableHybrid(state);
        return true;
    }

    static boolean canSync(SharedPreferences state) {
        return enabled(state) && hasCredentials(state);
    }

    static boolean hasCredentials(SharedPreferences state) {
        return !state.getString(ACCESS_KEY, "").isEmpty() || PhoneDirectory.registered(state);
    }

    static void checkConnection(ConnectivityManager connectivity, String origin) throws IOException, JSONException {
        HttpsURLConnection connection = connection(connectivity, origin, "/health");
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(8_000);
            connection.setReadTimeout(10_000);
            int status = connection.getResponseCode();
            if (status != 200) throw new RelayHttpException(status);
            if (!readResponse(connection.getInputStream(), 4096).optBoolean("ok")) throw new IOException();
        } finally {
            connection.disconnect();
        }
    }

    static boolean requiresRegistration(Exception error) {
        return error instanceof RelayHttpException && ((RelayHttpException) error).status == 403;
    }

    static String explain(Exception failure) {
        if (failure instanceof NetworkUnavailableException)
            return "İnternet ağı bekleniyor. Wi-Fi veya mobil veri açılınca yeniden denenecek.";
        if (failure instanceof RelayHttpException) {
            int status = ((RelayHttpException) failure).status;
            if (status == 401 || status == 403)
                return "Aile anahtarı kabul edilmedi veya servis erişimi engellendi.";
            if (status == 400)
                return "Servis isteği doğrulayamadı. Telefonun otomatik tarih ve saat ayarını kontrol et.";
            if (status == 404)
                return "Bu adreste CloseCells aktarım servisi bulunamadı.";
            return "Aktarım servisi geçici olarak yanıt veremedi (HTTP " + status + ").";
        }
        if (failure instanceof java.net.UnknownHostException)
            return "Servis adresi çözümlenemedi. Mobil veriyi kontrol et.";
        if (failure instanceof java.net.SocketTimeoutException)
            return "Bağlantı zaman aşımına uğradı. Mobil veriyi kontrol edip tekrar dene.";
        if (failure instanceof SecurityException)
            return "Ağ erişimi engellendi. Telefon ayarlarından CloseCells için mobil veriye izin ver.";
        if (failure instanceof java.net.ConnectException || failure instanceof java.net.NoRouteToHostException)
            return "Bu ağdan aktarım servisine ulaşılamadı. Bağlantı yeniden denenecek.";
        if (failure instanceof javax.net.ssl.SSLException)
            return "HTTPS güvenli bağlantısı kurulamadı. Telefonun tarih ve saatini kontrol et.";
        if (failure instanceof GeneralSecurityException)
            return "Telefonun CloseCells cihaz kimliği okunamadı.";
        if (failure instanceof JSONException)
            return "Servis beklenen CloseCells yanıtını vermedi.";
        return "İnternet aktarım servisine bağlanılamadı.";
    }

    private static final class RelayHttpException extends IOException {
        final int status;
        RelayHttpException(int status) { this.status = status; }
    }
    private static final class NetworkUnavailableException extends IOException {}

    static final String ACK_PREFIX = "relay-ack.";
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    static String normalizedUrl(String value) throws IOException {
        return RelaySettings.normalizeOrigin(value);
    }

    static JSONObject exchange(ConnectivityManager connectivity, String origin, String token, JSONObject input)
            throws IOException, GeneralSecurityException, JSONException {
        return exchange(connection(connectivity, origin, "/v1/sync"), token, input, DeviceKeys.identity());
    }

    static JSONObject exchange(HttpsURLConnection connection, String token, JSONObject input, KeyPair identity)
            throws IOException, GeneralSecurityException, JSONException {
        JSONObject response = post(connection, token, input, identity, false);
        JSONArray inbox = response.getJSONArray("inbox");
        JSONArray accepted = response.getJSONArray("accepted");
        if (inbox.length() > 20 || accepted.length() > 20) throw new IOException("Geçersiz aktarıcı yanıtı.");
        return response;
    }

    static JSONObject phone(ConnectivityManager connectivity, String origin, String token, JSONObject input)
            throws IOException, GeneralSecurityException, JSONException {
        return post(connection(connectivity, origin, "/v1/phone"), token, input, DeviceKeys.identity(), true);
    }

    private static HttpsURLConnection connection(ConnectivityManager connectivity, String origin, String route)
            throws IOException {
        Network network = connectivity == null ? null : connectivity.getActiveNetwork();
        if (network == null) throw new NetworkUnavailableException();
        return (HttpsURLConnection) network.openConnection(new URL(normalizedUrl(origin) + route));
    }

    private static JSONObject post(HttpsURLConnection connection, String token, JSONObject input,
                                   KeyPair identity, boolean phone)
            throws IOException, GeneralSecurityException, JSONException {
        try {
            String payload = input.toString();
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(identity.getPrivate());
            String domain = phone ? "CloseCells phone v1\n" : "CloseCells relay v1\n";
            signature.update((domain + payload).getBytes(StandardCharsets.UTF_8));

            connection.setRequestMethod("POST");
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(8_000);
            connection.setReadTimeout(10_000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("X-CloseCells-Key", BASE64.encodeToString(identity.getPublic().getEncoded()));
            connection.setRequestProperty("X-CloseCells-Signature", BASE64.encodeToString(signature.sign()));
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (java.io.OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int status = connection.getResponseCode();
            if (status == 200) return readResponse(connection.getInputStream(), 60_000);
            if (!phone) throw new RelayHttpException(status);
            String code = "";
            try {
                code = readResponse(connection.getErrorStream(), 4096).optString("error");
            } catch (IOException | JSONException ignored) { }
            throw new PhoneDirectory.RequestException(code, status);
        } finally {
            connection.disconnect();
        }
    }
    private static JSONObject readResponse(InputStream input, int limit) throws IOException, JSONException {
        if (input == null) throw new IOException("Aktarıcı yanıtı alınamadı.");
        try (InputStream in = input; ByteArrayOutputStream reply = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            for (int count; (count = in.read(buffer)) != -1;) {
                if (reply.size() + count > limit) throw new IOException("Aktarıcı yanıtı çok büyük.");
                reply.write(buffer, 0, count);
            }
            return new JSONObject(new String(reply.toByteArray(), StandardCharsets.UTF_8));
        }
    }

}
