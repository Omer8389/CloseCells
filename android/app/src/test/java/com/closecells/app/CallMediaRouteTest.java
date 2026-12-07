package com.closecells.app;

import org.junit.Test;
import org.webrtc.RTCStats;

import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public final class CallMediaRouteTest {
    private static final String CANDIDATE = "candidate:1 1 udp 10 192.168.0.5 43210 typ ";

    @Test public void selectedCandidatesDetectBothDirectAndRelayedMedia() {
        assertEquals(CallMediaRoute.P2P,
                CallMediaRoute.fromCandidates(CANDIDATE + "host", CANDIDATE + "prflx"));
        assertEquals(CallMediaRoute.TURN,
                CallMediaRoute.fromCandidates(CANDIDATE + "relay raddr 0.0.0.0", CANDIDATE + "srflx"));
        assertEquals(CallMediaRoute.TURN,
                CallMediaRoute.fromCandidates(CANDIDATE + "host", CANDIDATE + "relay"));
        assertEquals(CallMediaRoute.UNKNOWN, CallMediaRoute.fromCandidates(CANDIDATE + "host", null));
    }

    @Test public void statsFollowOnlyThePairActuallySelectedByWebRtc() {
        Map<String, RTCStats> stats = new HashMap<>();
        stats.put("transport", stat("transport", "transport", Map.of("selectedCandidatePairId", "direct")));
        stats.put("direct", pair("direct", "local", "remote"));
        stats.put("viaRelay", pair("viaRelay", "local", "relay"));
        stats.put("local", candidate("local-candidate", "local", "srflx"));
        stats.put("remote", candidate("remote-candidate", "remote", "host"));
        stats.put("relay", candidate("remote-candidate", "relay", "relay"));

        assertEquals(CallMediaRoute.P2P, CallMediaRoute.fromStats(stats));
        stats.put("transport", stat("transport", "transport", Map.of("selectedCandidatePairId", "viaRelay")));
        assertEquals(CallMediaRoute.TURN, CallMediaRoute.fromStats(stats));
        stats.put("transport", stat("transport", "transport", Map.of()));
        assertEquals(CallMediaRoute.UNKNOWN, CallMediaRoute.fromStats(stats));
    }

    private static RTCStats pair(String id, String local, String remote) {
        return stat("candidate-pair", id, Map.of("localCandidateId", local, "remoteCandidateId", remote));
    }

    private static RTCStats candidate(String type, String id, String candidateType) {
        return stat(type, id, Map.of("candidateType", candidateType));
    }

    private static RTCStats stat(String type, String id, Map<String, Object> attributes) {
        return new RTCStats(0, type, id, attributes);
    }
}
