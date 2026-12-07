package com.closecells.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.Signature;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

final class DirectInvite {
    static final String PREFIX = "closecells://p2p/";
    static final long LIFETIME = 12 * 60_000L;
    static final int MAX_WIRE = 22_000;
    private static final byte[] DOMAIN = "CloseCells direct invitation v1\n".getBytes(StandardCharsets.US_ASCII);

    final PairingLink identity;
    final long deadline;
    final String sdp;

    private DirectInvite(PairingLink identity, long deadline, String sdp) {
        this.identity = identity;
        this.deadline = deadline;
        this.sdp = sdp;
    }

    boolean offer() { return identity.type == PairingLink.INVITE; }

    boolean answers(DirectInvite offer) {
        return deadline == offer.deadline && identity.answers(offer.identity);
    }

    static String create(String identity, long deadline, String sdp, KeyPair keys)
            throws IOException, GeneralSecurityException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        try (DataOutputStream output = new DataOutputStream(buffer)) {
            output.writeLong(deadline);
            output.writeUTF(identity);
            output.writeUTF(PeerSignal.manualSdp(sdp));
        }
        byte[] payload = buffer.toByteArray();
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(keys.getPrivate());
        signer.update(DOMAIN);
        signer.update(payload);
        Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
        String wire = PREFIX + encoder.encodeToString(payload) + "." + encoder.encodeToString(signer.sign());
        if (wire.length() > MAX_WIRE) throw new IOException("P2P paketi çok büyük.");
        return wire;
    }

    static DirectInvite read(String wire, long now) throws IOException, GeneralSecurityException {
        if (!wire.startsWith(PREFIX) || wire.length() > MAX_WIRE) throw new IOException("P2P paketi geçersiz.");
        String[] fields = wire.substring(PREFIX.length()).split("\\.", -1);
        if (fields.length != 2) throw new IOException("P2P paketi eksik.");
        byte[] payload;
        byte[] signature;
        try {
            payload = Base64.getUrlDecoder().decode(fields[0]);
            signature = Base64.getUrlDecoder().decode(fields[1]);
        } catch (IllegalArgumentException invalid) {
            throw new IOException("P2P paketi geçersiz.", invalid);
        }
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(payload))) {
            long deadline = input.readLong();
            if (deadline <= now || deadline > now + LIFETIME + 60_000L) {
                throw new IOException("P2P paketinin süresi dolmuş veya telefonların saatleri farklı.");
            }
            PairingLink identity = PairingLink.read(input.readUTF(), now);
            String sdp = input.readUTF();
            if (input.available() != 0 || identity.messageKey == null || deadline > identity.expiresAt) {
                throw new IOException("P2P paketi geçersiz.");
            }
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(identity.signingKey);
            verifier.update(DOMAIN);
            verifier.update(payload);
            if (!verifier.verify(signature)) throw new IOException("P2P paketinin imzası geçersiz.");
            return new DirectInvite(identity, deadline, PeerSignal.manualSdp(sdp));
        }
    }
}
