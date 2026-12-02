package com.closecells.app;

import android.content.SharedPreferences;
import java.io.IOException;
import java.math.BigInteger;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

final class PhoneDirectory {
    static final String LOCAL_NUMBER = "phone-contact-number.";
    static final String VERIFIED_ORIGIN = "phone-directory-origin";
    static final String VERIFIED_NUMBER = "phone-directory-number";
    private static final Base64.Decoder WIRE_DECODER = Base64.getUrlDecoder();
    private static final Base64.Encoder STORAGE_ENCODER = Base64.getEncoder();
    private static final Base64.Encoder WIRE_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private PhoneDirectory() {}

    static boolean registered(SharedPreferences state) {
        return InternetRelay.origin(state).equals(state.getString(VERIFIED_ORIGIN, ""));
    }

    static String number(String input) throws IOException {
        String normalized = input.trim().replaceAll("[\\s().\\-]", "");
        if (!normalized.matches("\\+[1-9][0-9]{6,14}")) {
            throw new IOException("Numarayı ülke koduyla gir. Örnek +90 5XX XXX XX XX.");
        }
        return normalized;
    }

    static JSONObject request(String action) throws JSONException {
        return new JSONObject().put("action", action).put("time", System.currentTimeMillis())
                .put("nonce", UUID.randomUUID().toString());
    }

    static JSONObject start(String number, String profileName) throws GeneralSecurityException, IOException, JSONException {
        return request("start").put("number", number).put("name", profileName).put("consent", true)
                .put("encryption", WIRE_ENCODER.encodeToString(DeviceKeys.messageKeys().getPublic().getEncoded()));
    }

    static final class Contact {
        final String id;
        final String name;
        final PublicKey signing;
        final PublicKey encryption;

        private Contact(String id, String name, PublicKey signing, PublicKey encryption) {
            this.id = id;
            this.name = name;
            this.signing = signing;
            this.encryption = encryption;
        }

        static Contact read(JSONObject card) throws JSONException, GeneralSecurityException, IOException {
            String id = card.getString("id");
            String name = card.getString("name");
            String identity = card.getString("signing");
            String rsa = card.getString("encryption");
            if (!id.matches("[A-Za-z0-9_-]{43}") || !PairingLink.validName(name)
                    || !identity.matches("[A-Za-z0-9_-]{110,160}") || !rsa.matches("[A-Za-z0-9_-]{360,420}")) {
                throw new IOException("Kişi kimliği geçersiz.");
            }
            PublicKey signing = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(WIRE_DECODER.decode(identity)));
            RSAPublicKey encryption = (RSAPublicKey) KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(WIRE_DECODER.decode(rsa)));
            if (!PairingLink.fingerprint(signing).equals(id) || encryption.getModulus().bitLength() != 2048
                    || !BigInteger.valueOf(65537).equals(encryption.getPublicExponent())) {
                throw new IOException("Kişi kimliği doğrulanamadı.");
            }
            return new Contact(id, name, signing, encryption);
        }

        void save(SharedPreferences state, SharedPreferences.Editor editor, String alias)
                throws IOException {
            String signingKey = STORAGE_ENCODER.encodeToString(signing.getEncoded());
            String encryptionKey = STORAGE_ENCODER.encodeToString(encryption.getEncoded());
            if (!sameOrMissing(state, "signing." + id, signingKey) || !sameOrMissing(state, "encryption." + id, encryptionKey)) {
                throw new IOException("Bu kişinin cihaz anahtarı değişmiş. Yeni cihazı davetle doğrula.");
            }
            editor.putString("contact." + id, alias).putString("signing." + id, signingKey)
                    .putString("encryption." + id, encryptionKey);
        }
    }

    static void assignNumber(SharedPreferences state, SharedPreferences.Editor editor,
                             String number, String id) throws IOException {
        for (java.util.Map.Entry<String, ?> item : state.getAll().entrySet()) {
            if (item.getKey().startsWith(LOCAL_NUMBER) && number.equals(item.getValue())
                    && !(LOCAL_NUMBER + id).equals(item.getKey())) {
                if (!state.contains("contact." + id)) {
                    throw new IOException("Bu numaranın CloseCells cihazı değişmiş. Yeni cihazı davetle doğrula.");
                }
                editor.remove(item.getKey());
            }
        }
        editor.putString(LOCAL_NUMBER + id, number);
    }

    private static boolean sameOrMissing(SharedPreferences state, String key, String expected) {
        return !state.contains(key) || expected.equals(state.getString(key, ""));
    }

    static final class RequestException extends IOException {
        final String code;

        RequestException(String code, int status) {
            super(explain(code, status));
            this.code = code;
        }

        private static String explain(String code, int status) {
            switch (code) {
                case "phone_directory_unconfigured":
                    return "Bu aktarıcıda numara ile kişi ekleme henüz kurulmamış.";
                case "telegram_unconfigured":
                    return "Aktarıcıda Telegram doğrulaması henüz kurulmamış.";
                case "telegram_code_unavailable":
                    return "Telegram kodu gönderilemedi. Numaranın Telegram hesabına kayıtlı olduğunu kontrol et.";
                case "phone_registration_required":
                    return "Önce kendi numaranı Telegram ile doğrula.";
                case "phone_not_found":
                    return "Bu numara CloseCells’te bulunamadı. Kişi numarasını doğrulayıp bulunmaya izin vermeli.";
                case "own_number":
                    return "Kendi numaranı kişi olarak ekleyemezsin.";
                case "challenge_unavailable":
                    return "Bu kodun süresi veya deneme hakkı dolmuş. Yeni kod iste.";
                case "invalid_code":
                    return "Kod hatalı. Telegram’daki altı haneli kodu kontrol et.";
                case "phone_rate_limited":
                    return "Çok fazla istek yapıldı. Daha sonra tekrar dene.";
                case "invalid_phone_request":
                    return "Numarayı, görünen adı ve cihaz ayarlarını kontrol et.";
                default:
                    if (status == 404) return "HTTPS aktarıcısını numara eklemeyi destekleyen sürüme güncelle.";
                    if (status == 401 || status == 403) return "HTTPS aile erişim anahtarını kontrol et.";
                    return "Telefon numarası hizmeti şu anda yanıt vermiyor.";
            }
        }
    }
}
