package com.closecells.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.MGF1ParameterSpec;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PSource;
import javax.crypto.spec.SecretKeySpec;

final class MessageLink {
    static final String PREFIX = "closecells://mesaj/";
    static final int MAX_BYTES = 160;
    private static final int P2P_VIDEO = 4;
    private static final int GROUP = 5;
    static final int MAX_GROUP_BYTES = 370;
    private static final int RSA_BYTES = 256;
    private static final int IV_BYTES = 12;
    private static final int TAG_BYTES = 16;
    private static final SecureRandom RANDOM = new SecureRandom();
    static final long LIFETIME = 7 * 24 * 60 * 60 * 1000L;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
    private static final OAEPParameterSpec OAEP = new OAEPParameterSpec("SHA-256", "MGF1",
            MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT);

    final String sender;
    final String recipient;
    final String id;
    final long createdAt;
    final boolean signal;
    final boolean structured;
    final boolean p2pVideo;
    final boolean group;
    private final byte[] payload;
    private final byte[] signature;
    private final byte[] encrypted;

    private MessageLink(String sender, String recipient, String id, long createdAt,
                        byte[] payload, byte[] signature, byte[] encrypted, int version) {
        this.sender = sender;
        this.recipient = recipient;
        this.id = id;
        this.createdAt = createdAt;
        this.payload = payload;
        this.signature = signature;
        this.encrypted = encrypted;
        this.signal = version == 2;
        this.p2pVideo = version == P2P_VIDEO;
        this.group = version == GROUP;
        this.structured = version == 3 || p2pVideo;
    }

    static String create(String text, KeyPair signing, String recipient, PublicKey encryption, long now)
            throws IOException, GeneralSecurityException {
        return encode(text, signing, recipient, encryption, now, 1, UUID.randomUUID());
    }

    static String createSignal(String part, KeyPair signing, String recipient, PublicKey encryption, long now)
            throws IOException, GeneralSecurityException {
        return encode(part, signing, recipient, encryption, now, 2, UUID.randomUUID());
    }

    static String createStructured(String content, UUID id, KeyPair signing, String recipient,
                                   PublicKey encryption, long now) throws IOException, GeneralSecurityException {
        int version = ChatContent.isLargeVideo(content) ? P2P_VIDEO : 3;
        return encode(content, signing, recipient, encryption, now, version, id);
    }

    static String createGroup(String content, UUID id, KeyPair signing, String recipient,
                              PublicKey encryption, long now) throws IOException, GeneralSecurityException {
        return encode(content, signing, recipient, encryption, now, GROUP, id);
    }

    private static String encode(String text, KeyPair signing, String recipient, PublicKey encryption,
                                 long now, int version, UUID id) throws IOException, GeneralSecurityException {
        byte[] plaintext = text.getBytes(StandardCharsets.UTF_8);
        if (text.trim().isEmpty() || plaintext.length > (version == GROUP ? MAX_GROUP_BYTES : MAX_BYTES)) {
            throw new IOException("Kısa bir test mesajı yaz. Üst sınır 160 bayt.");
        }
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(Cipher.ENCRYPT_MODE, encryption, OAEP);
        byte[] encrypted = version == GROUP ? sealGroup(cipher, plaintext) : cipher.doFinal(plaintext);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(version);
            out.writeUTF(PairingLink.fingerprint(signing.getPublic()));
            out.writeUTF(recipient);
            out.writeUTF(id.toString());
            out.writeLong(now);
            out.write(encrypted);
        }
        byte[] payload = bytes.toByteArray();
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(signing.getPrivate());
        signature.update(payload);
        return PREFIX + ENCODER.encodeToString(payload) + "." + ENCODER.encodeToString(signature.sign());
    }

    static MessageLink read(String link, long now) throws IOException {
        if (!link.startsWith(PREFIX) || link.length() > 2048) throw new IOException("Geçersiz mesaj bağlantısı.");
        String[] parts = link.substring(PREFIX.length()).split("\\.", -1);
        if (parts.length != 2) throw new IOException("Eksik mesaj bağlantısı.");
        byte[] payload = DECODER.decode(parts[0]);
        byte[] signature = DECODER.decode(parts[1]);
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(payload))) {
            int version = in.readUnsignedByte();
            String sender = in.readUTF();
            String recipient = in.readUTF();
            String id = in.readUTF();
            long createdAt = in.readLong();
            int encryptedLength = in.available();
            boolean validSize = version == GROUP
                    ? encryptedLength > RSA_BYTES + IV_BYTES + TAG_BYTES
                        && encryptedLength <= RSA_BYTES + IV_BYTES + TAG_BYTES + MAX_GROUP_BYTES
                    : encryptedLength == RSA_BYTES;
            if ((version < 1 || version > GROUP) || !sender.matches("[A-Za-z0-9_-]{43}") ||
                    !recipient.matches("[A-Za-z0-9_-]{43}") || !UUID.fromString(id).toString().equals(id) ||
                    !validSize || signature.length < 8 || signature.length > 80) {
                throw new IOException("Geçersiz mesaj bağlantısı.");
            }
            long lifetime = version == 2 ? PeerSignal.LIFETIME : LIFETIME;
            if (createdAt <= now - lifetime || createdAt > now + 5 * 60 * 1000L) {
                throw new IOException("Mesajın süresi dolmuş veya cihaz saati farklı.");
            }
            byte[] encrypted = new byte[encryptedLength];
            in.readFully(encrypted);
            return new MessageLink(sender, recipient, id, createdAt, payload, signature, encrypted, version);
        }
    }

    String open(PublicKey senderKey, PrivateKey recipientKey) throws GeneralSecurityException, IOException {
        if (!sender.equals(PairingLink.fingerprint(senderKey))) throw new IOException("Gönderen eşleşmedi.");
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(senderKey);
        verifier.update(payload);
        if (!verifier.verify(signature)) throw new IOException("Mesaj imzası doğrulanamadı.");
        Cipher cipher = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        cipher.init(Cipher.DECRYPT_MODE, recipientKey, OAEP);
        byte[] plaintext = group ? openGroup(cipher) : cipher.doFinal(encrypted);
        if (plaintext.length == 0 || plaintext.length > (group ? MAX_GROUP_BYTES : MAX_BYTES)) {
            throw new IOException("Geçersiz mesaj uzunluğu.");
        }
        return new String(plaintext, StandardCharsets.UTF_8);
    }

    private static byte[] sealGroup(Cipher rsa, byte[] plaintext) throws GeneralSecurityException {
        byte[] key = new byte[16];
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(key);
        RANDOM.nextBytes(iv);
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new GCMParameterSpec(TAG_BYTES * 8, iv));
        byte[] wrapped = rsa.doFinal(key);
        byte[] sealed = aes.doFinal(plaintext);
        return java.nio.ByteBuffer.allocate(wrapped.length + iv.length + sealed.length)
                .put(wrapped).put(iv).put(sealed).array();
    }

    private byte[] openGroup(Cipher rsa) throws GeneralSecurityException {
        byte[] key = rsa.doFinal(encrypted, 0, RSA_BYTES);
        Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
        aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                new GCMParameterSpec(TAG_BYTES * 8, encrypted, RSA_BYTES, IV_BYTES));
        int start = RSA_BYTES + IV_BYTES;
        return aes.doFinal(encrypted, start, encrypted.length - start);
    }
}
