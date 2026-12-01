package com.closecells.app;

import org.junit.Test;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;

import static org.junit.Assert.*;

public final class PairingLinkTest {
    private static final long NOW = 1_800_000_000_000L;

    private KeyPair keys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    @Test
    public void twoDevicesExchangeInviteAndBoundResponse() throws Exception {
        KeyPair sender = keys();
        KeyPair receiver = keys();
        PairingLink invite = PairingLink.read(PairingLink.newInvite("Ömer", sender, NOW), NOW);
        PairingLink response = PairingLink.read(PairingLink.respond(invite, "Ayşe", receiver), NOW + 10);
        assertTrue(response.answers(invite));
        assertEquals("Ayşe", response.name);
        assertEquals(PairingLink.fingerprint(receiver.getPublic()), response.fingerprint);
        assertNotEquals(invite.fingerprint, response.fingerprint);
        PairingLink other = PairingLink.read(PairingLink.newInvite("Ömer", sender, NOW), NOW);
        assertFalse(response.answers(other));
    }

    @Test(expected = java.io.IOException.class)
    public void expiredInviteIsRejected() throws Exception {
        PairingLink.read(PairingLink.newInvite("Ömer", keys(), NOW), NOW + PairingLink.LIFETIME);
    }

    @Test
    public void corruptedSignatureIsRejected() throws Exception {
        String link = PairingLink.newInvite("Ömer", keys(), NOW);
        int index = link.lastIndexOf('.') + 4;
        String altered = link.substring(0, index) + (link.charAt(index) == 'A' ? 'B' : 'A') + link.substring(index + 1);
        try {
            PairingLink.read(altered, NOW);
            fail("Altered signature was accepted");
        } catch (java.io.IOException | java.security.GeneralSecurityException expected) {
            // An invalid signature may fail DER decoding or verification.
        }
    }
}
