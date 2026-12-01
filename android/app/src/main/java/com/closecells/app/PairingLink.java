package com.closecells.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.UUID;

final class PairingLink {
    static final String PREFIX = "closecells://davet/";
    static final int INVITE = 1;
    static final int RESPONSE = 2;
    static final long LIFETIME = 24 * 60 * 60 * 1000L;
    private static final long CLOCK_SKEW = 5 * 60 * 1000L;
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    final int type;
    final String name;
    final String nonce;
    final String target;
    final String fingerprint;
    final long expiresAt;
    final PublicKey signingKey;
    final PublicKey messageKey;

    private PairingLink(int type, String name, String nonce, String target,
                        String fingerprint, long expiresAt, PublicKey signingKey, PublicKey messageKey) {
        this.type = type;
        this.name = name;
        this.nonce = nonce;
        this.target = target;
        this.fingerprint = fingerprint;
        this.expiresAt = expiresAt;
        this.signingKey = signingKey;
        this.messageKey = messageKey;
    }

    static String newInvite(String name, KeyPair keys, long now)
            throws GeneralSecurityException, IOException {
        return encode(INVITE, name, UUID.randomUUID().toString(), "",
                now + LIFETIME, keys, null);
    }

    static String newInvite(String name, KeyPair keys, long now, PublicKey messageKey)
            throws GeneralSecurityException, IOException {
        return encode(INVITE, name, UUID.randomUUID().toString(), "", now + LIFETIME, keys, messageKey);
    }

    static String respond(PairingLink invite, String name, KeyPair keys)
            throws GeneralSecurityException, IOException {
        if (invite.type != INVITE) throw new IOException("Davet bekleniyor.");
        return encode(RESPONSE, name, invite.nonce, invite.fingerprint, invite.expiresAt, keys, null);
    }

    static String respond(PairingLink invite, String name, KeyPair keys, PublicKey messageKey)
            throws GeneralSecurityException, IOException {
        if (invite.type != INVITE) throw new IOException("Davet bekleniyor.");
        return encode(RESPONSE, name, invite.nonce, invite.fingerprint, invite.expiresAt,
                keys, invite.messageKey == null ? null : messageKey);
    }

    boolean answers(PairingLink invite) {
        return type == RESPONSE && invite.type == INVITE && nonce.equals(invite.nonce)
                && target.equals(invite.fingerprint) && expiresAt == invite.expiresAt;
    }

    static String fingerprint(PublicKey key) throws GeneralSecurityException {
        return ENCODER.encodeToString(MessageDigest.getInstance("SHA-256").digest(key.getEncoded()));
    }

    private static String encode(int type, String name, String nonce, String target,
                                 long expiry, KeyPair keys, PublicKey messageKey)
            throws GeneralSecurityException, IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(bytes)) {
            output.writeByte(messageKey == null ? 1 : 2);
            output.writeByte(type);
            output.writeUTF(name);
            output.writeUTF(nonce);
            output.writeUTF(target);
            output.writeLong(expiry);
            byte[] publicKey = keys.getPublic().getEncoded();
            output.writeShort(publicKey.length);
            output.write(publicKey);
            if (messageKey != null) {
                byte[] encodedMessageKey = messageKey.getEncoded();
                output.writeShort(encodedMessageKey.length);
                output.write(encodedMessageKey);
            }
        }
        byte[] payload = bytes.toByteArray();
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(keys.getPrivate());
        signer.update(payload);
        return PREFIX + ENCODER.encodeToString(payload) + "." + ENCODER.encodeToString(signer.sign());
    }

    static PairingLink read(String link, long now) throws GeneralSecurityException, IOException {
        if (!link.startsWith(PREFIX) || link.length() > 2048) throw new IOException("Bağlantı geçersiz.");
        String[] fields = link.substring(PREFIX.length()).split("\\.", -1);
        if (fields.length != 2 || fields[0].isEmpty() || fields[1].isEmpty()) {
            throw new IOException("Bağlantı eksik.");
        }
        byte[] payload = DECODER.decode(fields[0]);
        byte[] signature = DECODER.decode(fields[1]);
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            int version = input.readUnsignedByte();
            int type = input.readUnsignedByte();
            String name = input.readUTF();
            String nonce = input.readUTF();
            String target = input.readUTF();
            long expiry = input.readLong();
            int keyLength = input.readUnsignedShort();
            if ((version != 1 && version != 2) || (type != INVITE && type != RESPONSE)
                    || !validName(name) || !UUID.fromString(nonce).toString().equals(nonce)
                    || (type == INVITE ? !target.isEmpty() : !target.matches("[A-Za-z0-9_-]{43}"))
                    || keyLength == 0 || keyLength > 256 || keyLength > input.available()) {
                throw new IOException("Bağlantı biçimi geçersiz.");
            }
            byte[] encodedKey = new byte[keyLength];
            input.readFully(encodedKey);
            PublicKey key = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(encodedKey));
            PublicKey messageKey = null;
            if (version == 2) {
                int messageKeySize = input.readUnsignedShort();
                if (messageKeySize < 256 || messageKeySize > 512 || messageKeySize != input.available()) {
                    throw new IOException("Mesaj anahtarı geçersiz.");
                }
                byte[] messageKeyBytes = new byte[messageKeySize];
                input.readFully(messageKeyBytes);
                messageKey = KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(messageKeyBytes));
                if (((java.security.interfaces.RSAPublicKey) messageKey).getModulus().bitLength() != 2048) {
                    throw new IOException("Mesaj anahtarı geçersiz.");
                }
            }
            if (input.available() != 0) throw new IOException("Bağlantının sonu geçersiz.");
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(key);
            verifier.update(payload);
            if (!verifier.verify(signature)) throw new IOException("Bağlantının imzası geçersiz.");
            if (expiry <= now || expiry > now + LIFETIME + CLOCK_SKEW) {
                throw new IOException("Bağlantının süresi dolmuş veya cihaz saati farklı.");
            }
            return new PairingLink(type, name, nonce, target, fingerprint(key), expiry, key, messageKey);
        }
    }

    static boolean validName(String name) {
        return !name.trim().isEmpty() && name.length() <= 40
                && name.codePoints().noneMatch(c -> Character.isISOControl(c)
                        || Character.getType(c) == Character.FORMAT);
    }
}
