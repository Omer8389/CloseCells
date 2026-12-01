package com.closecells.app;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;

import static org.junit.Assert.*;

public final class RemotePairingTest {
    private static final long NOW = 1_800_000_000_000L;

    private static KeyPair signingKeys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static String readFile(String payload) throws IOException {
        return InvitationFiles.read(new ByteArrayInputStream(
                ("CloseCells/Invite/1\n" + payload).getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    public void signedFilesPairDevicesAndAllowEncryptedMessages() throws Exception {
        KeyPair inviter = signingKeys();
        KeyPair responder = signingKeys();
        KeyPair other = signingKeys();
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        KeyPair requesterMessages = rsa.generateKeyPair();
        KeyPair recipientMessages = rsa.generateKeyPair();

        String invitationFile = PairingLink.newInvite("Ömer", inviter, NOW, requesterMessages.getPublic());
        PairingLink invite = PairingLink.read(readFile(invitationFile), NOW);
        String responseFile = PairingLink.respond(invite, "Aile", responder, recipientMessages.getPublic());
        PairingLink response = PairingLink.read(readFile(responseFile), NOW);
        assertTrue(response.answers(invite));
        PairingLink differentInvite = PairingLink.read(
                PairingLink.newInvite("Ömer", inviter, NOW, requesterMessages.getPublic()), NOW);
        assertFalse(response.answers(differentInvite));
        String confirmation = readFile(InviteReceipt.create(response, inviter.getPrivate()));
        assertTrue(InviteReceipt.verifies(confirmation, response, invite.signingKey));
        assertFalse(InviteReceipt.verifies(confirmation, response, other.getPublic()));
        PairingLink differentResponse = PairingLink.read(
                PairingLink.respond(invite, "Başka cihaz", other, recipientMessages.getPublic()), NOW);
        assertFalse(InviteReceipt.verifies(confirmation, differentResponse, invite.signingKey));

        String frame = MessageLink.create("Merhaba", inviter, response.fingerprint, response.messageKey, NOW);
        assertEquals("Merhaba", MessageLink.read(frame, NOW).open(invite.signingKey, recipientMessages.getPrivate()));
    }

    @Test(expected = IOException.class)
    public void rejectsFilesThatAreNotPairingPayloads() throws Exception {
        readFile("https://example.com");
    }
}
