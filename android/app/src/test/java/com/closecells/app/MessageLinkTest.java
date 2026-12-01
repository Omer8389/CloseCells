package com.closecells.app;

import org.junit.Test;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import static org.junit.Assert.*;

public final class MessageLinkTest {
    private static final long NOW = 1_800_000_000_000L;

    private KeyPair keys(String algorithm) throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance(algorithm);
        if (algorithm.equals("EC")) generator.initialize(new ECGenParameterSpec("secp256r1"));
        else generator.initialize(2048);
        return generator.generateKeyPair();
    }

    @Test
    public void twoPairedDevicesCanExchangeText() throws Exception {
        KeyPair alice = keys("EC");
        KeyPair bob = keys("EC");
        KeyPair aliceMessage = keys("RSA");
        KeyPair bobMessage = keys("RSA");
        PairingLink invite = PairingLink.read(PairingLink.newInvite("Ömer", alice, NOW, aliceMessage.getPublic()), NOW);
        PairingLink response = PairingLink.read(PairingLink.respond(invite, "Ayşe", bob, bobMessage.getPublic()), NOW);
        assertTrue(response.answers(invite));
        assertArrayEquals(bobMessage.getPublic().getEncoded(), response.messageKey.getEncoded());
        String raw = MessageLink.create("Merhaba CloseCells 👋", alice, response.fingerprint, response.messageKey, NOW);
        MessageLink message = MessageLink.read(raw, NOW);
        assertEquals(response.fingerprint, message.recipient);
        assertEquals("Merhaba CloseCells 👋", message.open(invite.signingKey, bobMessage.getPrivate()));
        try {
            message.open(invite.signingKey, aliceMessage.getPrivate());
            fail("Wrong recipient key opened the message");
        } catch (GeneralSecurityException expected) { }

        String reply = MessageLink.create("Mesajın geldi", bob, invite.fingerprint, invite.messageKey, NOW);
        assertEquals("Mesajın geldi", MessageLink.read(reply, NOW)
                .open(response.signingKey, aliceMessage.getPrivate()));
    }

    @Test(expected = java.io.IOException.class)
    public void expiredMessageIsRejected() throws Exception {
        KeyPair bob = keys("EC");
        String raw = MessageLink.create("Merhaba", keys("EC"), PairingLink.fingerprint(bob.getPublic()),
                keys("RSA").getPublic(), NOW);
        MessageLink.read(raw, NOW + MessageLink.LIFETIME);
    }
}
