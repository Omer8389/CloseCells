package com.closecells.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

final class ChatContent {
    static final int FILE_LIMIT = 8 * 1024 * 1024;
    static final int SEALED_LIMIT = FILE_LIMIT + 2048;
    final String wire;
    final String kind;
    final String first;
    final String second;
    final int length;
    final byte[] key;
    final byte[] nonce;

    private ChatContent(String wire, String kind, String first, String second, int length, byte[] key, byte[] nonce) {
        this.wire = wire;
        this.kind = kind;
        this.first = first;
        this.second = second;
        this.length = length;
        this.key = key;
        this.nonce = nonce;
    }

    static ChatContent read(String wire) throws IOException {
        String[] fields = wire.split("\\|", -1);
        try {
            if (fields.length == 5 && fields[0].equals("F") && fields[1].matches("[ivd]")) {
                int size = Integer.parseInt(fields[2]);
                byte[] key = Base64.getUrlDecoder().decode(fields[3]);
                byte[] nonce = Base64.getUrlDecoder().decode(fields[4]);
                if (size > 16 && size <= SEALED_LIMIT && key.length == 32 && nonce.length == 12) {
                    return new ChatContent(wire, "F", fields[1], "", size, key, nonce);
                }
            }
            if (fields.length == 3) {
                switch (fields[0]) {
                    case "L":
                        double lat = Double.parseDouble(fields[1]);
                        double lng = Double.parseDouble(fields[2]);
                        if (Math.abs(lat) <= 90 && Math.abs(lng) <= 180) {
                            return small(wire, "L", Double.toString(lat), Double.toString(lng));
                        }
                        break;
                    case "C":
                        String name = decodeText(fields[1]);
                        String phone = fields[2];
                        if (!name.trim().isEmpty() && phone.matches("\\+?[0-9]{3,25}")) {
                            return small(wire, "C", name, phone);
                        }
                        break;
                    case "G":
                        if (uuid(fields[1]) && TicTacToe.valid(fields[2])) {
                            return small(wire, "G", fields[1], fields[2]);
                        }
                        break;
                    default:
                        break;
                }
            }
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Geçersiz sohbet eki.", invalid);
        }
        throw new IOException("Geçersiz sohbet eki.");
    }

    private static ChatContent small(String wire, String kind, String first, String second) {
        return new ChatContent(wire, kind, first, second, 0, null, null);
    }

    static boolean uuid(String id) {
        try {
            return UUID.fromString(id).toString().equals(id);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    static String encode(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static String decodeText(String wire) {
        return new String(Base64.getUrlDecoder().decode(wire), StandardCharsets.UTF_8)
                .replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
    }

    static String contact(String name, String phone) {
        String safeName = name == null ? "" : name.replaceAll("[\\p{Cntrl}\\p{Cf}]", " ").trim();
        if (safeName.isEmpty()) safeName = "Kişi";
        while (safeName.getBytes(StandardCharsets.UTF_8).length > 90) {
            safeName = safeName.substring(0, safeName.offsetByCodePoints(safeName.length(), -1));
        }
        return "C|" + encode(safeName.getBytes(StandardCharsets.UTF_8)) + "|" + phone;
    }

    String label() {
        switch (kind) {
            case "F":
                return first.equals("i") ? "Fotoğraf" : first.equals("v") ? "Video" : "Belge";
            case "L":
                return "Konum";
            case "C":
                return first + "\n" + second;
            default:
                return "XOX oyun daveti";
        }
    }
}
