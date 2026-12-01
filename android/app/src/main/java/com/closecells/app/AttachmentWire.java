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
    static final int PULL = 0;
    static final int DATA = 1;
    static final int LAST = 2;
    static final int DIRECT_BLOCK = 12 * 1024;
    static final int RELAY_BLOCK = 800;
    static final int DIRECT_FRAME = 17_000;
    private static final int HEADER = 21;
    private static final int TAG = 16;
    private static final byte[] DOMAIN = "CloseCells attachment/1".getBytes(StandardCharsets.US_ASCII);

    final String id;
    final int type;
    final int offset;
    final byte[] data;
    private final byte[] packed;

    private AttachmentWire(byte[] packed) {
        this.packed = packed;
        ByteBuffer buffer = ByteBuffer.wrap(packed);
        type = buffer.get() & 0xff;
        id = new UUID(buffer.getLong(), buffer.getLong()).toString();
        offset = buffer.getInt();
        data = Arrays.copyOfRange(packed, HEADER, packed.length - TAG);
    }

    static AttachmentWire read(String frame, boolean direct) {
        if (!frame.startsWith(PREFIX) || frame.length() > (direct ? DIRECT_FRAME : 1200)) {
            throw new IllegalArgumentException();
        }
        byte[] bytes = Base64.getUrlDecoder().decode(frame.substring(PREFIX.length()));
        if (bytes.length < HEADER + TAG) throw new IllegalArgumentException();
        AttachmentWire wire = new AttachmentWire(bytes);
        if (wire.type > LAST || (wire.type == PULL) != (wire.data.length == 0) || wire.offset < 0
                || wire.data.length > (direct ? DIRECT_BLOCK : RELAY_BLOCK)) throw new IllegalArgumentException();
        return wire;
    }

    static String pack(String id, int type, int offset, byte[] data, byte[] key) throws GeneralSecurityException {
        UUID uuid = UUID.fromString(id);
        byte[] bytes = ByteBuffer.allocate(HEADER + data.length + TAG).put((byte) type)
                .putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits())
                .putInt(offset).put(data).array();
        System.arraycopy(tag(bytes, key), 0, bytes, bytes.length - TAG, TAG);
        return PREFIX + ChatContent.encode(bytes);
    }

    boolean authentic(byte[] key) throws GeneralSecurityException {
        return MessageDigest.isEqual(tag(packed, key), Arrays.copyOfRange(packed, packed.length - TAG, packed.length));
    }

    private static byte[] tag(byte[] bytes, byte[] key) throws GeneralSecurityException {
        Mac mac = Mac.getInstance("HmacSHA256");
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        digest.update(DOMAIN);
        mac.init(new SecretKeySpec(digest.digest(key), "HmacSHA256"));
        mac.update(bytes, 0, bytes.length - TAG);
        return Arrays.copyOf(mac.doFinal(), TAG);
    }
}
