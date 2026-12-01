package com.closecells.app;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.util.Base64;

final class DeliveryReceipt {
    static final String PREFIX = "CC6-ACK:";
    private static final String CONTEXT = "CloseCells 0.06 teslim onayı ";

    private static Signature algorithm() throws GeneralSecurityException {
        return Signature.getInstance("SHA256withECDSA");
    }

    private static byte[] body(MessageLink message) {
        return (CONTEXT + message.id + ":" + message.sender + ":" + message.recipient)
                .getBytes(StandardCharsets.US_ASCII);
    }

    static String create(MessageLink message, PrivateKey recipientKey) throws GeneralSecurityException {
        Signature signature = algorithm();
        signature.initSign(recipientKey);
        signature.update(body(message));
        return PREFIX + message.id + ":"
                + Base64.getUrlEncoder().withoutPadding().encodeToString(signature.sign());
    }

    static boolean verifies(String frame, MessageLink message, PublicKey recipientKey)
            throws GeneralSecurityException {
        String prefix = PREFIX + message.id + ":";
        if (!frame.startsWith(prefix) || frame.length() > 240
                || !message.recipient.equals(PairingLink.fingerprint(recipientKey))) return false;
        Signature signature = algorithm();
        signature.initVerify(recipientKey);
        signature.update(body(message));
        return signature.verify(Base64.getUrlDecoder().decode(frame.substring(prefix.length())));
    }
}
