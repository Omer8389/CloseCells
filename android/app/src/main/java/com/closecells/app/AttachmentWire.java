package com.closecells.app;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

final class AttachmentWire {
    static final String PREFIX = MessageLink.PREFIX + "a18.";
    private static final String VIDEO_PREFIX = MessageLink.PREFIX + "a19.";
    static final int PULL = 0;
    static final int DATA = 1;
    static final int LAST = 2;
    static final int WAIT_STORAGE = 3;
    static final int DIRECT_BLOCK = 12 * 1024;
    static final int RELAY_BLOCK = 800;
    static final int DIRECT_FRAME = 17_000;
    private static final int HEADER = 21;
    private static final int VIDEO_HEADER = 25;
    private static final int TAG = 16;
    private static final byte[] DOMAIN = "CloseCells attachment/1".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] VIDEO_DOMAIN = "CloseCells attachment/2".getBytes(StandardCharsets.US_ASCII);

    final String id;
    final int type;
    final long offset;
    final boolean largeVideo;
    final byte[] data;
    private final byte[] packed;

    private AttachmentWire(byte[] packed, boolean largeVideo) {
        this.packed = packed;
        this.largeVideo = largeVideo;
        ByteBuffer buffer = ByteBuffer.wrap(packed);
        type = buffer.get() & 0xff;
        id = new UUID(buffer.getLong(), buffer.getLong()).toString();
        offset = largeVideo ? buffer.getLong() : buffer.getInt();
        data = Arrays.copyOfRange(packed, headerSize(largeVideo), packed.length - TAG);
    }

    static AttachmentWire read(String frame, boolean direct) {
        boolean largeVideo = largeVideoFrame(frame);
        if ((!largeVideo && !frame.startsWith(PREFIX)) || (largeVideo && !direct)
                || frame.length() > (direct ? DIRECT_FRAME : 1200)) {
            throw new IllegalArgumentException();
        }
        byte[] bytes = Base64.getUrlDecoder().decode(frame.substring(prefix(largeVideo).length()));
        if (bytes.length < headerSize(largeVideo) + TAG) throw new IllegalArgumentException();
        AttachmentWire wire = new AttachmentWire(bytes, largeVideo);
        boolean control = wire.type == PULL || wire.type == WAIT_STORAGE;
        if (wire.type > (largeVideo ? WAIT_STORAGE : LAST) || control != (wire.data.length == 0) || wire.offset < 0
                || wire.data.length > (direct ? DIRECT_BLOCK : RELAY_BLOCK)) throw new IllegalArgumentException();
        return wire;
    }

    static String pack(String id, int type, int offset, byte[] data, byte[] key) throws GeneralSecurityException {
        return pack(id, type, offset, data, key, false);
    }

    static String pack(String id, int type, long offset, byte[] data, byte[] key, boolean largeVideo)
            throws GeneralSecurityException {
        UUID uuid = UUID.fromString(id);
        ByteBuffer buffer = ByteBuffer.allocate(headerSize(largeVideo) + data.length + TAG).put((byte) type)
                .putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
        if (largeVideo) buffer.putLong(offset);
        else buffer.putInt(Math.toIntExact(offset));
        byte[] bytes = buffer.put(data).array();
        System.arraycopy(tag(bytes, key, largeVideo), 0, bytes, bytes.length - TAG, TAG);
        return prefix(largeVideo) + ChatContent.encode(bytes);
    }

    static boolean isFrame(String frame) {
        return frame.startsWith(PREFIX) || largeVideoFrame(frame);
    }

    static boolean largeVideoFrame(String frame) {
        return frame.startsWith(VIDEO_PREFIX);
    }

    private static String prefix(boolean largeVideo) {
        return largeVideo ? VIDEO_PREFIX : PREFIX;
    }

    private static int headerSize(boolean largeVideo) {
        return largeVideo ? VIDEO_HEADER : HEADER;
    }

    boolean authentic(byte[] key) throws GeneralSecurityException {
        return MessageDigest.isEqual(tag(packed, key, largeVideo),
                Arrays.copyOfRange(packed, packed.length - TAG, packed.length));
    }

    private static byte[] tag(byte[] bytes, byte[] key, boolean largeVideo) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(largeVideo ? VIDEO_DOMAIN : DOMAIN);
        mac.init(new SecretKeySpec(digest.digest(key), "HmacSHA256"));
        mac.update(bytes, 0, bytes.length - TAG);
        return Arrays.copyOf(mac.doFinal(), TAG);
    }
}
