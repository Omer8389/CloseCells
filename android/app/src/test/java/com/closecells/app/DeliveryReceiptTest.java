package com.closecells.app;

import org.junit.Test;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import static org.junit.Assert.*;

public final class DeliveryReceiptTest {
    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void receiptBindsRecipientAndMessage() throws Exception {
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair sender = ec.generateKeyPair();
        KeyPair recipient = ec.generateKeyPair();
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        KeyPair encryption = rsa.generateKeyPair();
        String recipientId = PairingLink.fingerprint(recipient.getPublic());
        MessageLink message = MessageLink.read(
                MessageLink.create("Merhaba 👋", sender, recipientId, encryption.getPublic(), NOW), NOW);
        assertEquals("Merhaba 👋", message.open(sender.getPublic(), encryption.getPrivate()));
        String receipt = DeliveryReceipt.create(message, recipient.getPrivate());
        assertTrue(DeliveryReceipt.verifies(receipt, message, recipient.getPublic()));
        assertFalse(DeliveryReceipt.verifies(receipt, message, sender.getPublic()));
        MessageLink another = MessageLink.read(
                MessageLink.create("Merhaba 👋", sender, recipientId, encryption.getPublic(), NOW), NOW);
        assertFalse(DeliveryReceipt.verifies(receipt, another, recipient.getPublic()));
    }
}
