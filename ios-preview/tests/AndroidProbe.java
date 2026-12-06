package com.closecells.app;

import java.security.*;
import java.security.spec.*;
import java.util.Base64;

public final class AndroidProbe {
    private static final Base64.Encoder ENCODE = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODE = Base64.getUrlDecoder();

    private static KeyPair generate(String algorithm) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
        if (algorithm.equals("EC")) generator.initialize(new ECGenParameterSpec("secp256r1"));
        else generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static KeyPair read(String algorithm, String publicKey, String privateKey) throws Exception {
        KeyFactory factory = KeyFactory.getInstance(algorithm);
        return new KeyPair(factory.generatePublic(new X509EncodedKeySpec(DECODE.decode(publicKey))),
                factory.generatePrivate(new PKCS8EncodedKeySpec(DECODE.decode(privateKey))));
    }

    public static void main(String[] args) throws Exception {
        if (args[0].equals("keys")) {
            for (String algorithm : new String[]{"EC", "RSA"}) {
                KeyPair pair = generate(algorithm);
                System.out.println(ENCODE.encodeToString(pair.getPublic().getEncoded()));
                System.out.println(ENCODE.encodeToString(pair.getPrivate().getEncoded()));
            }
            return;
        }
        KeyPair signing = read("EC", args[1], args[2]);
        KeyPair encryption = read("RSA", args[3], args[4]);
        long now = System.currentTimeMillis();
        switch (args[0]) {
            case "invite" -> System.out.println(PairingLink.newInvite(args[5], signing, now, encryption.getPublic()));
            case "respond" -> System.out.println(PairingLink.respond(PairingLink.read(args[6], now), args[5],
                    signing, encryption.getPublic()));
            case "invite-receipt" -> System.out.println(InviteReceipt.create(PairingLink.read(args[5], now), signing.getPrivate()));
            case "check-invite-receipt" -> System.out.println(InviteReceipt.verifies(args[7], PairingLink.read(args[6], now),
                    PairingLink.read(args[5], now).signingKey));
            case "message" -> {
                PairingLink target = PairingLink.read(args[5], now);
                String frame = MessageLink.create(args[6], signing, target.fingerprint, target.messageKey, now);
                System.out.println(MessageLink.read(frame, now).id);
                System.out.println(frame);
            }
            case "open" -> {
                MessageLink message = MessageLink.read(args[6], now);
                System.out.println(message.open(PairingLink.read(args[5], now).signingKey, encryption.getPrivate()));
                System.out.println(DeliveryReceipt.create(message, signing.getPrivate()));
            }
            case "check-delivery" -> System.out.println(DeliveryReceipt.verifies(args[7], MessageLink.read(args[6], now),
                    PairingLink.read(args[5], now).signingKey));
            default -> throw new IllegalArgumentException();
        }
    }
}
