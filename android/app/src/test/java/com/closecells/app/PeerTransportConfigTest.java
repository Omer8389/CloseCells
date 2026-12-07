package com.closecells.app;

import org.junit.Test;
import org.webrtc.PeerConnection;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class PeerTransportConfigTest {
    @Test public void initialManualIceFailureKeepsTheInvitationAliveUntilItsDeadline() {
        assertTrue(PeerTransport.waitAfterIceFailure(true, false));
        assertFalse(PeerTransport.waitAfterIceFailure(true, true));
        assertFalse(PeerTransport.waitAfterIceFailure(false, false));
    }

    @Test public void defaultRoutingIsAddedOnlyForManualConnections() {
        assertTrue(PeerTransport.connectionConfig(true).enableIceGatheringOnAnyAddressPorts);
        assertFalse(PeerTransport.connectionConfig(false).enableIceGatheringOnAnyAddressPorts);
    }

    @Test public void manualDiscoveryUsesExistingStunServersWithoutRelaying() {
        PeerConnection.RTCConfiguration direct = PeerTransport.connectionConfig(true);
        assertEquals(Arrays.asList("stun:stun.cloudflare.com:3478", "stun:stun.l.google.com:19302",
                "stun:stun.cloudflare.com:53"), stunUrls(direct));
        assertEquals(PeerConnection.TcpCandidatePolicy.ENABLED, direct.tcpCandidatePolicy);
    }

    private static List<String> stunUrls(PeerConnection.RTCConfiguration config) {
        return config.iceServers.stream().flatMap(server -> server.urls.stream()).collect(Collectors.toList());
    }
}
