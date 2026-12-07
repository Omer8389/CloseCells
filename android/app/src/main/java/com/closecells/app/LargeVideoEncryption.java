package com.closecells.app;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

final class LargeVideoEncryption {
    private static final int BLOCK = 64 * 1024;
    private static final int TAG = 16;
    private static final int MAX_METADATA = 1024;
    private final Cipher cipher;
    private final SecretKeySpec key;
    private final byte[] nonce;
    private final byte[] associatedData;

    private LargeVideoEncryption(String id, byte[] key, byte[] nonce) throws GeneralSecurityException {
        cipher = Cipher.getInstance("AES/GCM/NoPadding");
        this.key = new SecretKeySpec(key, "AES");
        this.nonce = nonce.clone();
        associatedData = ("CloseCells P2P video/1:" + id).getBytes(StandardCharsets.US_ASCII);
    }

    static void seal(Path video, Path encrypted, byte[] metadata, String id, byte[] key, byte[] nonce)
            throws GeneralSecurityException, IOException {
        LargeVideoEncryption encryption = new LargeVideoEncryption(id, key, nonce);
        long remaining = Files.size(video);
        if (metadata.length == 0 || metadata.length > MAX_METADATA || remaining <= ChatContent.FILE_LIMIT) {
            throw new IOException("Geçersiz video.");
        }
        byte[] block = new byte[BLOCK];
        try (DataInputStream in = input(video); DataOutputStream out = output(encrypted)) {
            out.writeInt(metadata.length);
            out.write(encryption.transform(Cipher.ENCRYPT_MODE, 0, metadata, metadata.length));
            for (long index = 1; remaining > 0; index++) {
                int count = (int) Math.min(remaining, BLOCK);
                in.readFully(block, 0, count);
                out.write(encryption.transform(Cipher.ENCRYPT_MODE, index, block, count));
                remaining -= count;
            }
            if (in.read() != -1) throw new IOException("Video aktarım sırasında değişti.");
        }
    }

    static byte[] open(Path encrypted, Path video, String id, ChatContent content)
            throws GeneralSecurityException, IOException {
        if (Files.size(encrypted) != content.length) throw new IOException("Aktarım eksik.");
        LargeVideoEncryption encryption = new LargeVideoEncryption(id, content.key, content.nonce);
        byte[] block = new byte[BLOCK + TAG];
        try (DataInputStream in = input(encrypted); DataOutputStream out = output(video)) {
            int size = in.readInt();
            if (size <= 0 || size > MAX_METADATA) throw new GeneralSecurityException("Geçersiz video bilgisi.");
            in.readFully(block, 0, size + TAG);
            byte[] metadata = encryption.transform(Cipher.DECRYPT_MODE, 0, block, size + TAG);
            long remaining = content.length - Integer.BYTES - size - TAG;
            long written = 0;
            for (long index = 1; remaining > 0; index++) {
                int count = (int) Math.min(remaining, block.length);
                if (count <= TAG) throw new GeneralSecurityException("Eksik video parçası.");
                in.readFully(block, 0, count);
                byte[] plain = encryption.transform(Cipher.DECRYPT_MODE, index, block, count);
                out.write(plain);
                written += plain.length;
                remaining -= count;
            }
            if (written <= ChatContent.FILE_LIMIT || in.read() != -1) {
                throw new GeneralSecurityException("Geçersiz video.");
            }
            return metadata;
        }
    }

    private byte[] transform(int mode, long index, byte[] input, int size) throws GeneralSecurityException {
        // One file key, with a distinct nonce for every record. Record zero authenticates the metadata.
        byte[] recordNonce = nonce.clone();
        ByteBuffer suffix = ByteBuffer.wrap(recordNonce);
        suffix.putLong(4, suffix.getLong(4) ^ index);
        cipher.init(mode, key, new GCMParameterSpec(TAG * Byte.SIZE, recordNonce));
        cipher.updateAAD(associatedData);
        return cipher.doFinal(input, 0, size);
    }

    private static DataInputStream input(Path file) throws IOException {
        return new DataInputStream(new BufferedInputStream(Files.newInputStream(file)));
    }

    private static DataOutputStream output(Path file) throws IOException {
        return new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(file)));
    }
}
