package com.closecells.app;

import org.junit.Test;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import static org.junit.Assert.*;

public final class InviteReceiptTest {
    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void oneAcceptanceRequiresTheOriginalInviterReceipt() throws Exception {
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair inviter = ec.generateKeyPair();
        KeyPair receiver = ec.generateKeyPair();
        KeyPair other = ec.generateKeyPair();
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        KeyPair messages = rsa.generateKeyPair();
        PairingLink invite = PairingLink.read(
                PairingLink.newInvite("Ömer", inviter, NOW, messages.getPublic()), NOW);
        String acceptance = PairingLink.respond(invite, "Ayşe", receiver, messages.getPublic());
        PairingLink response = PairingLink.read(acceptance, NOW);
        assertTrue(response.answers(invite));
        assertTrue((InviteReceipt.ACCEPT + acceptance).length() <= 1200);
        String receipt = InviteReceipt.create(response, inviter.getPrivate());
        assertTrue(InviteReceipt.verifies(receipt, response, invite.signingKey));
        assertFalse(InviteReceipt.verifies(receipt, response, other.getPublic()));
        PairingLink wrongReceiver = PairingLink.read(
                PairingLink.respond(invite, "Ayşe", other, messages.getPublic()), NOW);
        assertFalse(InviteReceipt.verifies(receipt, wrongReceiver, invite.signingKey));
    }
}
