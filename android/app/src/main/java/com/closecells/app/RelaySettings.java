package com.closecells.app;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;

final class RelaySettings {
    private static final String HEADER = "CloseCells İnternet Ayarları";
    private static final byte[] FILE_PREFIX = (HEADER + "\n").getBytes(StandardCharsets.UTF_8);
    private static final String ADDRESS_LABEL = "HTTPS servis adresi";
    private static final String KEY_LABEL = "Aile erişim anahtarı";
    private static final int MAX_FILE_BYTES = 4096;

    final String origin;
    final String accessKey;

    RelaySettings(String origin, String accessKey) throws IOException {
        this.origin = normalizeOrigin(origin);
        if (!validAccessKey(accessKey)) throw new IOException("Geçerli aile erişim anahtarını gir.");
        this.accessKey = accessKey;
    }

    static boolean validAccessKey(String value) {
        return value.matches("[A-Za-z0-9_-]{24,128}");
    }

    static boolean hasHeader(BufferedInputStream input) throws IOException {
        input.mark(FILE_PREFIX.length + 1);
        try {
            for (byte expected : FILE_PREFIX) {
                if (input.read() != (expected & 0xff)) return false;
            }
            return true;
        } finally {
            input.reset();
        }
    }

    static String normalizeOrigin(String value) throws IOException {
        try {
            URI uri = new URI(value.trim());
            if ("https".equalsIgnoreCase(uri.getScheme()) && uri.getHost() != null
                    && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && uri.getPort() != 0 && uri.getPort() <= 65535
                    && (uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))) {
                return "https://" + uri.getRawAuthority();
            }
        } catch (URISyntaxException invalid) {
            // The address field reports invalid origins with the same message.
        }
        throw new IOException("Yalnızca geçerli bir HTTPS servis adresi gir.");
    }

    static RelaySettings read(InputStream input) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[512];
        int size;
        while ((size = input.read(buffer)) != -1) {
            if (bytes.size() + size > MAX_FILE_BYTES) throw new IOException("Ayar dosyası çok büyük.");
            bytes.write(buffer, 0, size);
        }
        String data = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
        if (data.startsWith("\uFEFF")) data = data.substring(1);
        String[] lines = data.split("\\R");
        String address = null;
        String key = null;
        for (int index = 0; index + 1 < lines.length; index++) {
            String label = lines[index].trim();
            if (ADDRESS_LABEL.equals(label) && address == null) address = lines[++index].trim();
            else if (KEY_LABEL.equals(label) && key == null) key = lines[++index].trim();
            else if (ADDRESS_LABEL.equals(label) || KEY_LABEL.equals(label)) {
                throw new IOException("Ayar dosyasında birden fazla adres veya anahtar var.");
            }
        }
        if (address == null || key == null) throw new IOException("Ayar dosyasında adres veya anahtar eksik.");
        return new RelaySettings(address, key);
    }

    String asText() {
        return HEADER + "\n\n" + ADDRESS_LABEL + "\n" + origin
                + "\n\n" + KEY_LABEL + "\n" + accessKey + "\n";
    }
}
