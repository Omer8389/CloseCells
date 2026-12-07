package com.closecells.app;

import org.webrtc.RTCStats;

import java.util.Map;

enum CallMediaRoute {
    UNKNOWN, P2P, TURN;

    static CallMediaRoute fromCandidates(String local, String remote) {
        return classify(candidateType(local), candidateType(remote));
    }

    static CallMediaRoute fromStats(Map<String, RTCStats> stats) {
        for (RTCStats transport : stats.values()) {
            if (!"transport".equals(transport.getType())) continue;
            RTCStats pair = referenced(stats, transport, "selectedCandidatePairId");
            if (pair == null || !"candidate-pair".equals(pair.getType())) continue;
            CallMediaRoute route = classify(
                    typeOf(referenced(stats, pair, "localCandidateId"), "local-candidate"),
                    typeOf(referenced(stats, pair, "remoteCandidateId"), "remote-candidate"));
            if (route != UNKNOWN) return route;
        }
        return UNKNOWN;
    }

    private static RTCStats referenced(Map<String, RTCStats> stats, RTCStats record, String field) {
        Object id = record.getMembers().get(field);
        return id instanceof String ? stats.get(id) : null;
    }

    private static Object typeOf(RTCStats candidate, String expected) {
        return candidate != null && expected.equals(candidate.getType())
                ? candidate.getMembers().get("candidateType") : null;
    }

    private static String candidateType(String description) {
        if (description == null) return null;
        String[] fields = description.trim().split("\\s+", 9);
        return fields.length >= 8 && "typ".equals(fields[6]) ? fields[7] : null;
    }

    private static CallMediaRoute classify(Object local, Object remote) {
        if ("relay".equals(local) || "relay".equals(remote)) return TURN;
        return direct(local) && direct(remote) ? P2P : UNKNOWN;
    }

    private static boolean direct(Object type) {
        return "host".equals(type) || "srflx".equals(type) || "prflx".equals(type);
    }
}
