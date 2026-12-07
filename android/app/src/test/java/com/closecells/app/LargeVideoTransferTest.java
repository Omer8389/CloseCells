package com.closecells.app;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Random;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class LargeVideoTransferTest {
    @Rule public final TemporaryFolder temp = new TemporaryFolder();

    @Test public void p2pVideoExceedsLegacyLimitAndResumesFromTheSavedOffset() throws Exception {
        File sender = temp.newFolder();
        File receiver = temp.newFolder();
        String id = UUID.randomUUID().toString();
        String receivedId = AttachmentFiles.incomingId("peer", id);
        AttachmentFiles.Info video = AttachmentFiles.info("Aile.mp4", "video/mp4");
        Path source = temp.newFile().toPath();
        byte[] block = new byte[64 * 1024];
        Random random = new Random(12);
        try (java.io.OutputStream stream = Files.newOutputStream(source)) {
            for (int i = 0; i < 320; i++) {
                random.nextBytes(block);
                stream.write(block);
            }
            stream.write(block, 0, 113);
        }
        try (InputStream input = Files.newInputStream(source)) {
            assertThrows(IOException.class, () -> AttachmentFiles.stage(sender, id, video, "v", input));
        }
        ChatContent content;
        try (InputStream input = Files.newInputStream(source)) {
            content = AttachmentFiles.stageP2pVideo(sender, id, video, "v", input);
        }
        assertTrue(content.largeVideo());
        Path sealed = AttachmentFiles.localFile(sender, id, ".sealed").toPath();
        Path part = AttachmentFiles.localFile(receiver, receivedId, ".part").toPath();
        long interruption = 1_000_000;
        copyFrames(id, content, sealed, part, interruption);
        assertEquals(interruption, Files.size(part));
        assertThrows(IOException.class, () -> AttachmentFiles.finish(receiver, receivedId, id, content));
        copyFrames(id, content, sealed, part, content.length);
        AttachmentFiles.finish(receiver, receivedId, id, content);
        assertArrayEquals(digest(source), digest(AttachmentFiles.localFile(receiver, receivedId, ".ready").toPath()));

        String damagedId = UUID.randomUUID().toString();
        Path damaged = AttachmentFiles.localFile(receiver, damagedId, ".part").toPath();
        Files.move(part, damaged);
        try (RandomAccessFile file = new RandomAccessFile(damaged.toFile(), "rw")) {
            file.seek(content.length - 1);
            int value = file.readUnsignedByte();
            file.seek(content.length - 1);
            file.write(value ^ 1);
        }
        assertThrows(GeneralSecurityException.class, () -> AttachmentFiles.finish(receiver, damagedId, id, content));
        assertFalse(AttachmentFiles.localFile(receiver, damagedId, ".ready").exists());
        assertFalse(AttachmentFiles.localFile(receiver, damagedId, ".tmp").exists());
    }

    @Test public void smallP2pVideoKeepsLegacyManifestAndVideoSelectedAsDocumentKeepsItsType() throws Exception {
        File directory = temp.newFolder();
        AttachmentFiles.Info video = AttachmentFiles.info("Kısa.mp4", "video/mp4");
        byte[] bytes = {1, 3, 4, 6};
        ChatContent content = AttachmentFiles.stageP2pVideo(directory, UUID.randomUUID().toString(), video,
                "d", new ByteArrayInputStream(bytes));
        assertFalse(content.largeVideo());
        assertEquals("F", content.kind);
        assertEquals("d", content.first);
    }

    @Test public void largeVideoUsesSignedDirectOnlyManifestAndOffsetsBeyondTwoGigabytes() throws Exception {
        KeyPairGenerator signing = KeyPairGenerator.getInstance("EC");
        signing.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair sender = signing.generateKeyPair();
        KeyPair recipient = signing.generateKeyPair();
        KeyPairGenerator messages = KeyPairGenerator.getInstance("RSA");
        messages.initialize(2048);
        KeyPair encryption = messages.generateKeyPair();
        UUID id = UUID.randomUUID();
        long offset = 3L * 1024 * 1024 * 1024;
        byte[] key = new byte[32];
        String metadata = "V|" + (offset + 100) + "|" + ChatContent.encode(key)
                + "|" + ChatContent.encode(new byte[12]);
        long now = 1_800_000_000_000L;
        MessageLink link = MessageLink.read(MessageLink.createStructured(metadata, id, sender,
                PairingLink.fingerprint(recipient.getPublic()), encryption.getPublic(), now), now);
        assertTrue(link.p2pVideo);
        assertTrue(link.structured);
        assertEquals(offset + 100, ChatContent.read(link.open(sender.getPublic(), encryption.getPrivate())).length);
        String receipt = DeliveryReceipt.create(link, recipient.getPrivate());
        assertTrue(DeliveryReceipt.verifies(receipt, link, recipient.getPublic()));

        String pull = AttachmentWire.pack(link.id, AttachmentWire.PULL, offset, new byte[0], key, true);
        assertTrue(AttachmentWire.isFrame(pull));
        AttachmentWire decoded = AttachmentWire.read(pull, true);
        assertTrue(decoded.largeVideo);
        assertEquals(offset, decoded.offset);
        assertTrue(decoded.authentic(key));
        assertThrows(IllegalArgumentException.class, () -> AttachmentWire.read(pull, false));
        String data = AttachmentWire.pack(link.id, AttachmentWire.DATA, offset, new byte[]{1}, key, true);
        assertThrows(IllegalArgumentException.class, () -> AttachmentWire.read(data, false));
        String lowStorage = AttachmentWire.pack(link.id, AttachmentWire.WAIT_STORAGE, offset, new byte[0], key, true);
        AttachmentWire notice = AttachmentWire.read(lowStorage, true);
        assertEquals(AttachmentWire.WAIT_STORAGE, notice.type);
        assertEquals(offset, notice.offset);
        assertTrue(notice.authentic(key));
        assertThrows(IllegalArgumentException.class, () -> AttachmentWire.read(lowStorage, false));
    }

    private static void copyFrames(String id, ChatContent content, Path source, Path partial, long end) throws Exception {
        try (RandomAccessFile input = new RandomAccessFile(source.toFile(), "r");
             RandomAccessFile output = new RandomAccessFile(partial.toFile(), "rw")) {
            long offset = output.length();
            input.seek(offset);
            output.seek(offset);
            byte[] bytes = new byte[AttachmentWire.DIRECT_BLOCK];
            while (offset < end) {
                int count = (int) Math.min(end - offset, bytes.length);
                input.readFully(bytes, 0, count);
                String frame = AttachmentWire.pack(id, AttachmentWire.DATA, offset,
                        Arrays.copyOf(bytes, count), content.key, true);
                AttachmentWire packet = AttachmentWire.read(frame, true);
                assertTrue(packet.authentic(content.key));
                assertEquals(output.length(), packet.offset);
                output.write(packet.data);
                offset += count;
            }
        }
    }

    private static byte[] digest(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] bytes = new byte[64 * 1024];
        try (InputStream input = Files.newInputStream(path)) {
            for (int count; (count = input.read(bytes)) != -1;) digest.update(bytes, 0, count);
        }
        return digest.digest();
    }
}
