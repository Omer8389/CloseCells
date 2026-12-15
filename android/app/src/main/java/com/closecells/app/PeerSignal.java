package com.closecells.app;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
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
        return encode(type, session, sdp, MAX_PARTS);
    }

    static List<String> encode(String type, String session, String sdp, int maxParts) throws IOException {
        return encode(type, session, sdp, maxParts, MAX_SDP);
    }

    static List<String> encode(String type, String session, String sdp, int maxParts, int maxBytes) throws IOException {
        byte[] plain = sdp.getBytes(StandardCharsets.UTF_8);
        if (plain.length > maxBytes) throw new IOException("ICE description is too large");
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(plain);
        }
        String data = Base64.getUrlEncoder().withoutPadding().encodeToString(compressed.toByteArray());
        int count = (data.length() + PART_SIZE - 1) / PART_SIZE;
        if (count > maxParts) throw new IOException("Too many ICE description parts");
        List<String> parts = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            parts.add(type + "." + session + "." + index + "." + count + "."
                    + data.substring(index * PART_SIZE, Math.min(data.length(), (index + 1) * PART_SIZE)));
        }
        return parts;
    }

    static PeerSignal read(String text) throws IOException {
        return read(text, "[oa]|i[0-9]{1,2}", MAX_PARTS);
    }

    static PeerSignal read(String text, String types, int maxParts) throws IOException {
        String[] fields = text.split("\\.", 5);
        if (fields.length != 5 || !fields[0].matches(types)
                || !fields[1].matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                || !fields[2].matches("[0-9]{1,2}") || !fields[3].matches("[0-9]{1,2}")
                || !fields[4].matches("[A-Za-z0-9_-]{1," + PART_SIZE + "}")) {
            throw new IOException("Invalid ICE part");
        }
        int index = Integer.parseInt(fields[2]);
        int count = Integer.parseInt(fields[3]);
        if (count > maxParts || index >= count) throw new IOException("Invalid ICE part number");
        return new PeerSignal(fields[0], fields[1], index, count, fields[4]);
    }

    static String decode(String[] parts) throws IOException {
        return decode(parts, MAX_SDP);
    }

    static String decode(String[] parts, int maxBytes) throws IOException {
        byte[] compressed = Base64.getUrlDecoder().decode(String.join("", parts));
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(compressed));
             ByteArrayOutputStream plain = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[512];
            int size;
            while ((size = gzip.read(buffer)) != -1) {
                if (plain.size() + size > maxBytes) throw new IOException("ICE description is too large");
                plain.write(buffer, 0, size);
            }
            return new String(plain.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static String internetSdp(String sdp) throws IOException {
        return filterSdp(sdp, SdpCandidates.INTERNET_UDP);
    }

    static String initialSdp(String sdp) throws IOException {
        return filterSdp(sdp, SdpCandidates.NONE);
    }

    static String manualSdp(String sdp) throws IOException {
        return manualSdp(sdp, false);
    }

    static String manualSdp(String sdp, boolean cellular) throws IOException {
        return manualSdp(sdp, cellular, Collections.emptySet());
    }

    static String manualSdp(String sdp, boolean cellular, Set<String> gathered) throws IOException {
        if (sdp.length() > MAX_SDP) throw new IOException("P2P bağlantı bilgisi çok büyük.");
        String filtered = filterSdp(sdp, cellular ? SdpCandidates.MOBILE_DIRECT : SdpCandidates.DIRECT);
        if (!gathered.isEmpty()) {
            StringBuilder complete = new StringBuilder(filtered);
            for (String candidate : gathered) {
                String line = "a=" + candidate + "\r\n";
                if (complete.length() + line.length() <= MAX_SDP && complete.indexOf("\r\n" + line) == -1) {
                    complete.append(line);
                }
            }
            filtered = complete.toString();
        }
        if (!cellular && hasCandidates(sdp) && !hasCandidates(filtered)) {
            throw new IOException("P2P için uygun ağ adresi bulunamadı.");
        }
        return filtered;
    }

    static String directInternetCandidate(String candidate) {
        return manualCandidate(candidate, false);
    }

    static boolean hasCandidates(String sdp) {
        return sdp.startsWith("a=candidate:") || sdp.contains("\na=candidate:");
    }

    static List<Candidate> manualOfferCandidates(String sdp) throws IOException {
        String mid = null;
        List<String> endpoints = new ArrayList<>();
        for (String line : sdp.split("\\r?\\n")) {
            if (line.startsWith("a=mid:")) mid = line.substring("a=mid:".length());
            if (line.startsWith("a=candidate:")) {
                String endpoint = manualCandidate(line.substring(2), true);
                if (endpoint != null) endpoints.add(endpoint);
            }
        }
        if (endpoints.isEmpty()) return Collections.emptyList();
        if (!validMid(mid)) throw new IOException("Invalid ICE media ID");
        List<Candidate> candidates = new ArrayList<>(endpoints.size());
        for (String endpoint : endpoints) candidates.add(new Candidate(mid, endpoint));
        return candidates;
    }

    private enum SdpCandidates { NONE, INTERNET_UDP, MOBILE_DIRECT, DIRECT }

    private static String filterSdp(String sdp, SdpCandidates policy) throws IOException {
        boolean allowLocal = policy == SdpCandidates.DIRECT;
        boolean manual = allowLocal || policy == SdpCandidates.MOBILE_DIRECT;
        StringBuilder filtered = new StringBuilder();
        Set<String> manualCandidates = manual ? new LinkedHashSet<>() : null;
        int channels = 0;
        for (String line : sdp.split("\\r?\\n")) {
            if (line.startsWith("m=")) {
                if (!line.startsWith("m=application ")) throw new IOException("Unexpected media in ICE description");
                channels++;
                // A masked connection address must be paired with the ICE placeholder port.
                if (manual) line = line.replaceFirst("^m=application [1-9][0-9]*(?= )", "m=application 9");
            }
            if (line.startsWith("a=candidate:")) {
                String candidate = manual ? manualCandidate(line.substring(2), allowLocal)
                        : policy == SdpCandidates.NONE ? null : publicCandidate(line.substring(2));
                if (candidate == null || (manual && !manualCandidates.add(candidate))) continue;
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
        return candidate(candidate, false, false);
    }

    static String callCandidate(String candidate) {
        return candidate(candidate, true, false);
    }

    private static String manualCandidate(String value, boolean allowLocal) {
        String endpoint = candidate(value, allowLocal, true);
        if (endpoint == null || endpoint.endsWith(" typ relay")) return null;
        if (!endpoint.endsWith(" typ srflx")) return endpoint;
        // Keep the fields required by ICE without sharing the private base or port.
        String address = endpoint.split(" ")[4];
        return endpoint + " raddr " + (address.contains(":") ? "::" : "0.0.0.0") + " rport 9";
    }

    private static String candidate(String candidate, boolean allowLocalOrRelay, boolean allowTcp) {
        if (candidate.length() > 512 || !candidate.startsWith("candidate:") || candidate.indexOf('\n') >= 0
                || candidate.indexOf('\r') >= 0) return null;
        String[] fields = candidate.trim().split(" +");
        if (fields.length < 8 || !fields[0].matches("candidate:[A-Za-z0-9+/]{1,32}")
                || !"1".equals(fields[1])
                || !fields[3].matches("[0-9]{1,10}") || !fields[5].matches("[0-9]{1,5}")
                || Integer.parseInt(fields[5]) == 0 || Integer.parseInt(fields[5]) > 65535
                || !"typ".equals(fields[6])) return null;
        String type = fields[7];
        String address = fields[4];
        boolean host = "host".equals(type);
        if (!(host || "srflx".equals(type) || (allowLocalOrRelay && "relay".equals(type)))) return null;
        boolean publiclyRoutable = publicAddress(address);
        if (!publiclyRoutable && !(allowLocalOrRelay && host && localAddress(address))) return null;
        String endpoint = String.join(" ", java.util.Arrays.copyOf(fields, 8));
        // Keep related addresses out of shared descriptions.
        if ("UDP".equalsIgnoreCase(fields[2])) return endpoint;
        if (!allowTcp || !host || !publiclyRoutable || !"TCP".equalsIgnoreCase(fields[2])) return null;

        // TCP candidates need the socket role. Native passive sockets have a listening port.
        for (int i = 8; i + 1 < fields.length; i += 2) {
            if (!"tcptype".equals(fields[i])) continue;
            String role = fields[i + 1];
            int port = Integer.parseInt(fields[5]);
            if (("active".equals(role) && port == 9) || ("passive".equals(role) && port > 9)) {
                return endpoint + " tcptype " + role;
            }
            return null;
        }
        return null;
    }

    static String directSummary(String sdp) {
        int ipv4 = 0;
        int ipv6 = 0;
        int local = 0;
        int tcp = 0;
        int listeningTcp = 0;
        for (String line : sdp.split("\\r?\\n")) {
            if (!line.startsWith("a=candidate:")) continue;
            String[] fields = line.split(" ");
            if (fields.length < 8) continue;
            if ("TCP".equalsIgnoreCase(fields[2])) {
                tcp++;
                if (line.endsWith(" tcptype passive")) listeningTcp++;
            } else if (!publicAddress(fields[4])) local++;
            else if (fields[4].contains(":")) ipv6++;
            else ipv4++;
        }
        return "UDP IPv4 " + ipv4 + " · IPv6 " + ipv6 + " · Yerel " + local
                + " · TCP " + tcp + " (" + listeningTcp + " dinleyen)";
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

    private static boolean localAddress(String address) {
        if (address.matches("[A-Za-z0-9-]{1,63}\\.local")) return true;
        if (!address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) return false;
        try {
            byte[] bytes = InetAddress.getByName(address).getAddress();
            int first = bytes[0] & 0xff;
            int second = bytes[1] & 0xff;
            return first == 10 || (first == 172 && second >= 16 && second <= 31)
                    || (first == 192 && second == 168);
        } catch (IOException invalid) {
            return false;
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
