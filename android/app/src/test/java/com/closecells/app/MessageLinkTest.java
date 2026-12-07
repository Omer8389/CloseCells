package com.closecells.app;

import org.junit.Test;

import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.UUID;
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

    @Test
    public void groupPacketFitsRelayAndCanOnlyBeOpenedByItsRecipient() throws Exception {
        KeyPair sender = keys("EC");
        KeyPair recipient = keys("EC");
        KeyPair recipientEncryption = keys("RSA");
        KeyPair otherEncryption = keys("RSA");
        String payload = "A".repeat(MessageLink.MAX_GROUP_BYTES);
        String raw = MessageLink.createGroup(payload, UUID.randomUUID(), sender,
                PairingLink.fingerprint(recipient.getPublic()), recipientEncryption.getPublic(), NOW);
        assertTrue(raw.length() <= 1200);
        MessageLink packet = MessageLink.read(raw, NOW);
        assertTrue(packet.group);
        assertEquals(payload, packet.open(sender.getPublic(), recipientEncryption.getPrivate()));
        assertThrows(GeneralSecurityException.class, () -> packet.open(sender.getPublic(), otherEncryption.getPrivate()));
        String receipt = DeliveryReceipt.create(packet, recipient.getPrivate());
        assertTrue(DeliveryReceipt.verifies(receipt, packet, recipient.getPublic()));
        assertThrows(java.io.IOException.class, () -> MessageLink.createGroup(payload + "A", UUID.randomUUID(),
                sender, packet.recipient, recipientEncryption.getPublic(), NOW));
    }

    @Test(expected = java.io.IOException.class)
    public void expiredMessageIsRejected() throws Exception {
        KeyPair bob = keys("EC");
        String raw = MessageLink.create("Merhaba", keys("EC"), PairingLink.fingerprint(bob.getPublic()),
                keys("RSA").getPublic(), NOW);
        MessageLink.read(raw, NOW + MessageLink.LIFETIME);
    }
}
