package com.closecells.app;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class ChatAttachmentTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test public void attachmentManifestUsesExistingRecipientKeysAndSignedReceipt() throws Exception {
        KeyPairGenerator signing = KeyPairGenerator.getInstance("EC");
        signing.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair left = signing.generateKeyPair();
        KeyPair right = signing.generateKeyPair();
        KeyPairGenerator messages = KeyPairGenerator.getInstance("RSA");
        messages.initialize(2048);
        KeyPair encryption = messages.generateKeyPair();
        long now = 1_800_000_000_000L;
        UUID id = UUID.randomUUID();
        String content = "L|38.4237|27.1428";
        String packet = MessageLink.createStructured(content, id, left, PairingLink.fingerprint(right.getPublic()),
                encryption.getPublic(), now);
        MessageLink received = MessageLink.read(packet, now);
        assertTrue(received.structured);
        assertFalse(received.signal);
        assertEquals(id.toString(), received.id);
        assertEquals(content, received.open(left.getPublic(), encryption.getPrivate()));
        String ack = DeliveryReceipt.create(received, right.getPrivate());
        assertTrue(DeliveryReceipt.verifies(ack, received, right.getPublic()));
        assertFalse(DeliveryReceipt.verifies(ack, received, left.getPublic()));
    }

    @Test public void profilePhotoAndRemovalRetainSeparateRevisions() throws Exception {
        java.io.File directory = temp.newFolder("profile");
        String id = UUID.randomUUID().toString();
        byte[] photo = {1, 2, 3, 4};
        ChatContent attachment = AttachmentFiles.stage(directory, id,
                AttachmentFiles.info("Profil.png", "image/png"), "i", new ByteArrayInputStream(photo));
        ChatContent profile = ChatContent.read(ChatContent.profile("i", 56, attachment));
        assertEquals("F", profile.kind);
        assertEquals("i", profile.first);
        assertEquals(56, profile.profileRevision);
        assertFalse(profile.largeVideo());
        String receiverId = UUID.randomUUID().toString();
        Files.copy(AttachmentFiles.localFile(directory, id, ".sealed").toPath(),
                AttachmentFiles.localFile(directory, receiverId, ".part").toPath());
        AttachmentFiles.finish(directory, receiverId, id, profile);
        assertArrayEquals(photo, Files.readAllBytes(AttachmentFiles.localFile(directory, receiverId, ".ready").toPath()));

        ChatContent removal = ChatContent.read(ChatContent.profile("v", 57, null));
        assertEquals("P", removal.kind);
        assertEquals("v", removal.first);
        assertEquals(57, removal.profileRevision);
        assertThrows(IOException.class, () -> ChatContent.read("P|i|0"));
        assertThrows(IOException.class, () -> ChatContent.read("PV|i|5|" + attachment.wire.substring(4)));
    }

    @Test public void largeProfileVideoKeepsTheP2pOnlyEnvelope() throws Exception {
        String key = ChatContent.encode(new byte[32]);
        String nonce = ChatContent.encode(new byte[12]);
        ChatContent video = ChatContent.read("V|" + (ChatContent.FILE_LIMIT + 64) + "|" + key + "|" + nonce);
        String profile = ChatContent.profile("v", 58, video);
        ChatContent payload = ChatContent.read(profile);
        assertEquals("v", payload.first);
        assertEquals(58, payload.profileRevision);
        assertTrue(payload.largeVideo());

        KeyPairGenerator signing = KeyPairGenerator.getInstance("EC");
        signing.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair sender = signing.generateKeyPair();
        KeyPair receiver = signing.generateKeyPair();
        KeyPairGenerator keys = KeyPairGenerator.getInstance("RSA");
        keys.initialize(2048);
        KeyPair encryption = keys.generateKeyPair();
        long now = System.currentTimeMillis();
        String frame = MessageLink.createStructured(profile, UUID.randomUUID(), sender,
                PairingLink.fingerprint(receiver.getPublic()), encryption.getPublic(), now);
        MessageLink envelope = MessageLink.read(frame, now);
        assertTrue(envelope.p2pVideo);
        assertEquals(profile, envelope.open(sender.getPublic(), encryption.getPrivate()));
    }

    @Test public void encryptedFileRoundTripUsesMultipleBatchesAndRejectsTampering() throws Exception {
        java.io.File sender = temp.newFolder("sender");
        java.io.File receiver = temp.newFolder("receiver");
        String id = UUID.randomUUID().toString();
        String local = AttachmentFiles.incomingId("sender", id);
        byte[] original = new byte[31_534];
        new Random(17).nextBytes(original);
        ChatContent content = AttachmentFiles.stage(sender, id,
                AttachmentFiles.info("Aile notu.txt", "text/plain"), "d", new ByteArrayInputStream(original));
        byte[] ciphertext = Files.readAllBytes(AttachmentFiles.localFile(sender, id, ".sealed").toPath());
        assertEquals(content.length, ciphertext.length);
        assertFalse(Arrays.equals(original, ciphertext));
        assertNotEquals(local, AttachmentFiles.incomingId("other sender", id));

        Path part = AttachmentFiles.localFile(receiver, local, ".part").toPath();
        int blocks = 0;
        try (java.io.OutputStream output = Files.newOutputStream(part)) {
            for (int offset = 0; offset < ciphertext.length; blocks++) {
                int end = Math.min(ciphertext.length, offset + AttachmentWire.RELAY_BLOCK);
                String frame = AttachmentWire.pack(id, AttachmentWire.DATA, offset,
                        Arrays.copyOfRange(ciphertext, offset, end), content.key);
                assertTrue(frame.length() <= 1_200);
                AttachmentWire decoded = AttachmentWire.read(frame, false);
                assertEquals(id, decoded.id);
                assertEquals(offset, decoded.offset);
                assertTrue(decoded.authentic(content.key));
                output.write(decoded.data);
                offset = end;
            }
        }
        assertTrue(blocks > 12);
        AttachmentFiles.finish(receiver, local, id, content);
        assertArrayEquals(original, Files.readAllBytes(AttachmentFiles.localFile(receiver, local, ".ready").toPath()));
        ciphertext[25] ^= 1;
        Files.write(part, ciphertext);
        assertThrows(GeneralSecurityException.class, () -> AttachmentFiles.finish(receiver, local, id, content));
        assertArrayEquals(original, Files.readAllBytes(AttachmentFiles.localFile(receiver, local, ".ready").toPath()));
    }

    @Test public void directFramesAllowLargeAuthenticatedChunksButRelayRejectsThem() throws Exception {
        byte[] key = new byte[32];
        byte[] data = new byte[AttachmentWire.DIRECT_BLOCK];
        new Random(19).nextBytes(data);
        String frame = AttachmentWire.pack(UUID.randomUUID().toString(), AttachmentWire.LAST, 800, data, key);
        AttachmentWire received = AttachmentWire.read(frame, true);
        assertTrue(received.authentic(key));
        assertArrayEquals(data, received.data);
        assertThrows(IllegalArgumentException.class, () -> AttachmentWire.read(frame, false));
        byte[] wrong = key.clone();
        wrong[0] = 1;
        assertFalse(received.authentic(wrong));
        byte[] changed = java.util.Base64.getUrlDecoder().decode(frame.substring(AttachmentWire.PREFIX.length()));
        changed[20] ^= 1;
        assertFalse(AttachmentWire.read(AttachmentWire.PREFIX + ChatContent.encode(changed), true).authentic(key));
    }

    @Test public void fileSizeAndMediaTypeAreValidatedBeforeSharing() throws Exception {
        java.io.File sender = temp.newFolder();
        String id = UUID.randomUUID().toString();
        AttachmentFiles.Info document = AttachmentFiles.info("Dosya", "text/plain");
        assertThrows(IOException.class, () -> AttachmentFiles.stage(sender, id, document, "d",
                new ByteArrayInputStream(new byte[ChatContent.FILE_LIMIT + 1])));
        assertThrows(IOException.class, () -> AttachmentFiles.stage(sender, id, document, "v",
                new ByteArrayInputStream(new byte[]{1})));
        assertFalse(AttachmentFiles.localFile(sender, id, ".ready").exists());
    }

    @Test public void contactsCoordinatesAndBoardHaveBoundedValidContent() throws Exception {
        ChatContent card = ChatContent.read(ChatContent.contact("Ömer", "+905555555555"));
        assertEquals("Ömer", card.first);
        assertEquals("+905555555555", card.second);
        assertThrows(IOException.class, () -> ChatContent.read("C|w5ZtZXI|tel:123"));
        assertThrows(IOException.class, () -> ChatContent.read("L|91|27.1428"));
        assertThrows(IOException.class, () -> ChatContent.read("L|NaN|27.1428"));
        assertTrue(TicTacToe.valid("03142"));
        assertEquals('X', TicTacToe.winner("03142"));
        assertFalse(TicTacToe.valid("031425"));
        assertFalse(TicTacToe.valid("01201"));
        assertEquals(' ', TicTacToe.winner("012453786"));
    }

}
