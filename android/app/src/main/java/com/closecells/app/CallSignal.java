package com.closecells.app;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class CallSignal {
    static final String PREFIX = "c.";
    private static final String TYPES = "[rvybefoa]|i[0-9]{1,2}|s[1-9][0-9]{0,8}";
    private static final int MAX_PARTS = 48;
    private static final int MAX_PACKETS = 96;
    // Two video sections repeat the codec list, but compress into the same bounded frame queue.
    private static final int MAX_CALL_SDP = 48_000;

    static boolean dualVideo(boolean video, String capability) {
        return video && "2".equals(capability);
    }

    private static boolean isDescription(String type) {
        return "o".equals(type) || "a".equals(type);
    }

    static List<String> encode(String type, String id, String payload) throws IOException {
        List<String> parts = isDescription(type)
                ? PeerSignal.encode(type, id, payload, MAX_PARTS, MAX_CALL_SDP)
                : PeerSignal.encode(type, id, payload, MAX_PARTS);
        List<String> frames = new ArrayList<>(parts.size());
        for (String part : parts) frames.add(PREFIX + part);
        return frames;
    }

    static String description(String sdp, boolean video) throws IOException {
        return description(sdp, video, false);
    }

    static String description(String sdp, boolean video, boolean dual) throws IOException {
        StringBuilder result = new StringBuilder();
        int audio = 0;
        int cameras = 0;
        for (String line : sdp.split("\\r?\\n")) {
            if (line.startsWith("m=")) {
                if (line.matches("m=audio [0-9]+ UDP/TLS/RTP/SAVPF .+")) audio++;
                else if (line.matches("m=video [0-9]+ UDP/TLS/RTP/SAVPF .+")) cameras++;
                else throw new IOException("Arama oturumunda geçersiz medya kanalı.");
            }
            if (line.startsWith("a=candidate:") || line.startsWith("a=remote-candidates:")
                    || line.equals("a=end-of-candidates")) continue;
            if (line.startsWith("c=IN IP4 ")) line = "c=IN IP4 0.0.0.0";
            if (line.startsWith("c=IN IP6 ")) line = "c=IN IP6 ::";
            if (line.startsWith("o=")) {
                String[] fields = line.split(" ");
                if (fields.length != 6) throw new IOException("Geçersiz oturum kaynağı.");
                fields[5] = "IP6".equals(fields[4]) ? "::" : "0.0.0.0";
                line = String.join(" ", fields);
            }
            result.append(line).append("\r\n");
        }
        if (audio != 1 || cameras != (!video ? 0 : dual ? 2 : 1)) throw new IOException("Arama türü eşleşmedi.");
        return result.toString();
    }

    static String screenMid(String description) throws IOException {
        int videos = 0;
        boolean screen = false;
        for (String line : description.split("\\r?\\n")) {
            if (line.startsWith("m=")) {
                boolean video = line.startsWith("m=video ");
                if (video) videos++;
                screen = video && videos == 2;
            }
            if (screen && line.startsWith("a=mid:") && PeerSignal.validMid(line.substring(6))) {
                return line.substring(6);
            }
        }
        throw new IOException("Ekran kanalının kimliği eksik.");
    }

    static final class Candidate {
        final String mid;
        final int line;
        final String sdp;

        private Candidate(String mid, int line, String sdp) {
            this.mid = mid;
            this.line = line;
            this.sdp = sdp;
        }

        static Candidate read(String payload) throws IOException {
            return read(payload, false);
        }

        static Candidate read(String payload, boolean dual) throws IOException {
            String[] fields = payload.split("\\n", 3);
            if (fields.length != 3 || !PeerSignal.validMid(fields[0])
                    || !fields[1].matches(dual ? "[012]" : "[01]")) throw new IOException("Geçersiz ICE kanalı.");
            String candidate = PeerSignal.callCandidate(fields[2]);
            if (candidate == null) throw new IOException("Geçersiz ICE adresi.");
            return new Candidate(fields[0], Integer.parseInt(fields[1]), candidate);
        }
    }

    static final class Packet {
        final String type;
        final String id;
        final String payload;

        Packet(String type, String id, String payload) {
            this.type = type;
            this.id = id;
            this.payload = payload;
        }
    }

    static final class Inbox {
        private final Map<String, Assembly> partial = new LinkedHashMap<>();
        private final Map<String, Long> completed = new LinkedHashMap<>();

        Packet read(String peer, String text, long now) throws IOException {
            if (!text.startsWith(PREFIX)) throw new IOException("Geçersiz arama sinyali.");
            PeerSignal part = PeerSignal.read(text.substring(PREFIX.length()), TYPES, MAX_PARTS);
            partial.values().removeIf(packet -> packet.expires <= now);
            completed.values().removeIf(expires -> expires <= now);
            String key = peer + "." + part.session + "." + part.type;
            if (completed.containsKey(key)) return null;
            Assembly packet = partial.get(key);
            if (packet == null) {
                if (partial.size() >= MAX_PACKETS) partial.remove(partial.keySet().iterator().next());
                packet = new Assembly(part.count, now + PeerSignal.LIFETIME);
                partial.put(key, packet);
            }
            if (packet.parts.length != part.count) throw new IOException("Arama sinyali parça sayısı değişti.");
            if (packet.parts[part.index] == null) {
                packet.parts[part.index] = part.data;
                packet.received++;
            }
            if (packet.received < packet.parts.length) return null;
            partial.remove(key);
            if (completed.size() >= 256) completed.remove(completed.keySet().iterator().next());
            completed.put(key, now + PeerSignal.LIFETIME);
            return new Packet(part.type, part.session, isDescription(part.type)
                    ? PeerSignal.decode(packet.parts, MAX_CALL_SDP) : PeerSignal.decode(packet.parts));
        }
    }

    private static final class Assembly {
        final String[] parts;
        final long expires;
        int received;

        Assembly(int count, long expires) {
            parts = new String[count];
            this.expires = expires;
        }
    }
}
