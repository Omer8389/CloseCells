package com.closecells.app;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;

final class InviteReceipt {
    static final String ACCEPT = "CC7-ACCEPT:";
    static final String ACK = "CC7-INVITE-ACK:";

    private static byte[] body(PairingLink response) {
        return ("CloseCells 0.07 davet onayı:" + response.nonce + ":" + response.target
                + ":" + response.fingerprint + ":" + response.expiresAt)
                .getBytes(StandardCharsets.US_ASCII);
    }

    static String create(PairingLink response, PrivateKey inviter)
            throws GeneralSecurityException {
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initSign(inviter);
        signature.update(body(response));
        return ACK + response.nonce + ":"
                + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
    }

    static boolean verifies(String frame, PairingLink response, PublicKey inviter)
            throws GeneralSecurityException {
        String prefix = ACK + response.nonce + ":";
        if (!frame.startsWith(prefix) || frame.length() > 245
                || !response.target.equals(PairingLink.fingerprint(inviter))) return false;
        Signature signature = Signature.getInstance("SHA256withECDSA");
        signature.initVerify(inviter);
        signature.update(body(response));
        return signature.verify(Base64.getUrlDecoder().decode(frame.substring(prefix.length())));
    }
}
