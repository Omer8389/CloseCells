package com.closecells.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

final class PeerSignal {
    static final int MAX_PARTS = 24;
    static final long LIFETIME = 90_000;
    private static final int PART_SIZE = 106;
    private static final int MAX_SDP = 12_000;

    final String type;
    final String session;
    final int index;
    final int count;
    final String data;

    private PeerSignal(String type, String session, int index, int count, String data) {
        this.type = type;
        this.session = session;
        this.index = index;
        this.count = count;
        this.data = data;
    }

    static List<String> encode(String type, String session, String sdp) throws IOException {
        byte[] plain = sdp.getBytes(StandardCharsets.UTF_8);
        if (plain.length > MAX_SDP) throw new IOException("ICE description is too large");
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(plain);
        }
        String data = Base64.getUrlEncoder().withoutPadding().encodeToString(compressed.toByteArray());
        int count = (data.length() + PART_SIZE - 1) / PART_SIZE;
        if (count > MAX_PARTS) throw new IOException("Too many ICE description parts");
        List<String> parts = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            parts.add(type + "." + session + "." + index + "." + count + "."
                    + data.substring(index * PART_SIZE, Math.min(data.length(), (index + 1) * PART_SIZE)));
        }
        return parts;
    }

    static PeerSignal read(String text) throws IOException {
        String[] fields = text.split("\\.", 5);
        if (fields.length != 5 || !fields[0].matches("[oa]|i[0-9]{1,2}")
                || !fields[1].matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                || !fields[2].matches("[0-9]{1,2}") || !fields[3].matches("[0-9]{1,2}")
                || !fields[4].matches("[A-Za-z0-9_-]{1," + PART_SIZE + "}")) {
            throw new IOException("Invalid ICE part");
        }
        int index = Integer.parseInt(fields[2]);
        int count = Integer.parseInt(fields[3]);
        if (count > MAX_PARTS || index >= count) throw new IOException("Invalid ICE part number");
        return new PeerSignal(fields[0], fields[1], index, count, fields[4]);
    }

    static String decode(String[] parts) throws IOException {
        byte[] compressed = Base64.getUrlDecoder().decode(String.join("", parts));
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream plain = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[512];
            int size;
            while ((size = gzip.read(buffer)) != -1) {
                if (plain.size() + size > MAX_SDP) throw new IOException("ICE description is too large");
                plain.write(buffer, 0, size);
            }
            return new String(plain.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static String internetSdp(String sdp) throws IOException {
        return filterSdp(sdp, true);
    }

    static String initialSdp(String sdp) throws IOException {
        return filterSdp(sdp, false);
    }

    private static String filterSdp(String sdp, boolean includeCandidates) throws IOException {
        StringBuilder filtered = new StringBuilder();
        int channels = 0;
        for (String line : sdp.split("\\r?\\n")) {
            if (line.startsWith("m=")) {
                if (!line.startsWith("m=application ")) throw new IOException("Unexpected media in ICE description");
                channels++;
            }
            if (line.startsWith("a=candidate:")) {
                String candidate = includeCandidates ? publicCandidate(line.substring(2)) : null;
                if (candidate == null) continue;
                line = "a=" + candidate;
            }
            if (line.startsWith("a=remote-candidates:") || line.equals("a=end-of-candidates")) continue;
            if (line.startsWith("c=IN IP4 ")) line = "c=IN IP4 0.0.0.0";
            if (line.startsWith("c=IN IP6 ")) line = "c=IN IP6 ::";
            if (line.startsWith("o=")) {
                String[] fields = line.split(" ");
                if (fields.length != 6) throw new IOException("Invalid ICE origin");
                fields[5] = "IP6".equals(fields[4]) ? "::" : "0.0.0.0";
                line = String.join(" ", fields);
            }
            filtered.append(line).append("\r\n");
        }
        if (channels != 1) throw new IOException("Exactly one data channel is required");
        return filtered.toString();
    }

    static String publicCandidate(String candidate) {
        if (candidate.length() > 512 || !candidate.startsWith("candidate:") || candidate.indexOf('\n') >= 0
                || candidate.indexOf('\r') >= 0) return null;
        String[] fields = candidate.trim().split(" +");
        if (fields.length < 8 || !fields[0].matches("candidate:[A-Za-z0-9+/]{1,32}")
                || !"1".equals(fields[1]) || !"UDP".equalsIgnoreCase(fields[2])
                || !fields[3].matches("[0-9]{1,10}") || !fields[5].matches("[0-9]{1,5}")
                || Integer.parseInt(fields[5]) == 0 || Integer.parseInt(fields[5]) > 65535
                || !"typ".equals(fields[6]) || !(fields[7].equals("host") || fields[7].equals("srflx"))
                || !publicAddress(fields[4])) return null;
        // Keep only the public endpoint. Related addresses can reveal private interfaces.
        return String.join(" ", java.util.Arrays.copyOf(fields, 8));
    }

    static boolean validMid(String mid) {
        return mid != null && mid.matches("[A-Za-z0-9_-]{1,32}");
    }

    static final class Candidate {
        final String mid;
        final String sdp;

        private Candidate(String mid, String sdp) {
            this.mid = mid;
            this.sdp = sdp;
        }

        static Candidate read(String text) throws IOException {
            int separator = text.indexOf('\n');
            if (separator <= 0 || !validMid(text.substring(0, separator))) throw new IOException("Invalid ICE media ID");
            String candidate = publicCandidate(text.substring(separator + 1));
            if (candidate == null) throw new IOException("Invalid public ICE candidate");
            return new Candidate(text.substring(0, separator), candidate);
        }
    }

    private static boolean publicAddress(String value) {
        if (!(value.matches("[0-9]+(\\.[0-9]+){3}")
                || (value.indexOf(':') >= 0 && value.matches("[0-9a-fA-F:.]+")))) return false;
        try {
            byte[] bytes = InetAddress.getByName(value).getAddress();
            if (bytes.length == 16) {
                // Globally routed IPv6 unicast, excluding the documentation prefix.
                return (bytes[0] & 0xe0) == 0x20
                        && !(bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0x0d && (bytes[3] & 0xff) == 0xb8);
            }
            int a = bytes[0] & 0xff;
            int b = bytes[1] & 0xff;
            int c = bytes[2] & 0xff;
            return a > 0 && a < 224 && a != 10 && a != 127
                    && !(a == 100 && b >= 64 && b <= 127)
                    && !(a == 169 && b == 254) && !(a == 172 && b >= 16 && b <= 31)
                    && !(a == 192 && (b == 168 || (b == 0 && (c == 0 || c == 2))))
                    && !(a == 198 && (b == 18 || b == 19 || (b == 51 && c == 100)))
                    && !(a == 203 && b == 0 && c == 113);
        } catch (IOException invalid) {
            return false;
        }
    }
}
