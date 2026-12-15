package com.closecells.app;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.Assert.*;

public final class CallSignalTest {
    private static final String AUDIO = "v=0\r\no=- 1 1 IN IP4 192.168.0.5\r\ns=-\r\nt=0 0\r\n"
            + "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\nc=IN IP4 192.168.0.5\r\n"
            + "a=candidate:1 1 udp 10 192.168.0.5 43210 typ host\r\n";
    private static final String VIDEO = "m=video 9 UDP/TLS/RTP/SAVPF 96\r\nc=IN IP4 0.0.0.0\r\n";

    @Test public void videoInvitationRequiresBothPhonesToOptIn() {
        assertTrue(CallSignal.dualVideo(true, "2"));
        assertFalse(CallSignal.dualVideo(false, "2"));
        assertFalse(CallSignal.dualVideo(true, "1"));
        assertFalse(CallSignal.dualVideo(true, "3"));
    }

    @Test public void displayIsTheSecondNegotiatedVideoSection() throws Exception {
        String dual = AUDIO + VIDEO + "a=mid:camera\r\n" + VIDEO + "a=mid:display-2\r\n";
        String clean = CallSignal.description(dual, true, true);
        assertEquals("display-2", CallSignal.screenMid(clean));
        assertFalse(clean.contains("192.168."));
        assertThrows(IOException.class, () -> CallSignal.description(dual, true));
        assertThrows(IOException.class, () -> CallSignal.description(dual, false, true));
        assertThrows(IOException.class, () -> CallSignal.description(dual + VIDEO, true, true));
        assertThrows(IOException.class, () -> CallSignal.description(AUDIO + VIDEO, true, true));
        assertThrows(IOException.class, () -> CallSignal.screenMid(AUDIO + VIDEO + VIDEO));
        String host = "candidate:1 1 udp 10 192.168.0.5 43210 typ host";
        assertEquals(2, CallSignal.Candidate.read("2\n2\n" + host, true).line);
        assertThrows(IOException.class, () -> CallSignal.Candidate.read("3\n3\n" + host, true));
    }

    @Test public void largeCameraAndScreenDescriptionKeepsOtherLimitsIntact() throws Exception {
        String codecList = "a=rtpmap:96 VP8/90000\r\n".repeat(320);
        String dual = AUDIO + VIDEO + "a=mid:1\r\n" + codecList + VIDEO + "a=mid:2\r\n" + codecList;
        String id = UUID.randomUUID().toString();
        assertThrows(IOException.class, () -> PeerSignal.encode("o", id, dual));
        assertThrows(IOException.class, () -> CallSignal.encode("i1", id, dual));
        assertThrows(IOException.class, () -> CallSignal.encode("a", id, dual.repeat(4)));
        CallSignal.Inbox inbox = new CallSignal.Inbox();
        CallSignal.Packet result = null;
        for (String part : CallSignal.encode("a", id, dual)) {
            assertTrue(part.length() <= MessageLink.MAX_BYTES);
            result = inbox.read("peer", part, 0);
        }
        assertNotNull(result);
        assertEquals(dual, result.payload);
    }

    @Test public void audioAndVideoDescriptionsExcludeAddressesAndKeepMedia() throws Exception {
        String filtered = CallSignal.description(AUDIO + VIDEO, true);
        assertFalse(filtered.contains("192.168.0.5"));
        assertFalse(filtered.contains("a=candidate:"));
        assertTrue(filtered.contains("m=audio"));
        assertTrue(filtered.contains("m=video"));
        assertThrows(IOException.class, () -> CallSignal.description(AUDIO + VIDEO, false));
        assertThrows(IOException.class, () -> CallSignal.description(AUDIO, true));
        assertThrows(IOException.class, () -> CallSignal.description(AUDIO + "m=application 9 DTLS/SCTP 5000", false));
    }

    @Test public void outOfOrderChunksFitSignedSignalFormatAndAreAppliedOnce() throws Exception {
        String expected = CallSignal.description(AUDIO + VIDEO, true);
        String id = UUID.randomUUID().toString();
        List<String> parts = new ArrayList<>(CallSignal.encode("o", id, expected));
        assertTrue(parts.size() > 1);
        Collections.reverse(parts);
        CallSignal.Inbox inbox = new CallSignal.Inbox();
        for (int i = 0; i < parts.size(); i++) {
            String part = parts.get(i);
            assertTrue(part.length() <= MessageLink.MAX_BYTES);
            assertThrows(IOException.class, () -> PeerSignal.read(part));
            CallSignal.Packet packet = inbox.read("peer", part, i);
            if (i + 1 < parts.size()) assertNull(packet);
            else {
                assertNotNull(packet);
                assertEquals("o", packet.type);
                assertEquals(id, packet.id);
                assertEquals(expected, packet.payload);
            }
            assertNull(inbox.read("peer", part, i));
        }
    }

    @Test public void callCandidatesSupportLocalAndTurnWithoutChangingMessaging() throws Exception {
        String host = "candidate:1 1 udp 10 192.168.0.5 43210 typ host";
        String relay = "candidate:2 1 udp 10 1.1.1.1 43210 typ relay raddr 192.168.0.5 rport 43110";
        assertEquals(host, CallSignal.Candidate.read("0\n0\n" + host).sdp);
        CallSignal.Candidate candidate = CallSignal.Candidate.read("1\n1\n" + relay);
        assertEquals(1, candidate.line);
        assertEquals("candidate:2 1 udp 10 1.1.1.1 43210 typ relay", candidate.sdp);
        assertNull(PeerSignal.publicCandidate(host));
        assertNull(PeerSignal.publicCandidate(relay));
        assertThrows(IOException.class, () -> CallSignal.Candidate.read("0\n2\n" + host));
    }

    @Test public void missedCallEndsKeepTheirMeaningOnBothPhones() throws Exception {
        for (Calls.RingEnd expected : Calls.RingEnd.values()) {
            String id = UUID.randomUUID().toString();
            String frame = CallSignal.encode("e", id, expected.payload).get(0);
            CallSignal.Packet packet = new CallSignal.Inbox().read("peer", frame, 0);
            assertEquals(expected, Calls.RingEnd.read(packet.payload));
            for (boolean outgoing : new boolean[]{true, false}) {
                for (boolean remote : new boolean[]{true, false}) {
                    boolean shouldNotify = expected == Calls.RingEnd.TIMEOUT
                            || (expected == Calls.RingEnd.HUNG_UP && !outgoing && remote);
                    assertEquals(shouldNotify, expected.isMissed(Calls.Stage.RINGING, outgoing, remote));
                    assertFalse(expected.isMissed(Calls.Stage.CONNECTING, outgoing, remote));
                    assertFalse(expected.isMissed(Calls.Stage.CONNECTED, outgoing, remote));
                    assertFalse(expected.isMissed(Calls.Stage.RECONNECTING, outgoing, remote));
                }
            }
        }
        assertEquals(Calls.RingEnd.HUNG_UP, Calls.RingEnd.read("1"));
    }

    @Test public void screenSharingCanStartAndStopRepeatedlyInOneCall() throws Exception {
        CallSignal.Inbox inbox = new CallSignal.Inbox();
        String id = UUID.randomUUID().toString();
        for (int update : new int[]{1, 3, 2, 4}) {
            String type = "s" + update;
            String state = update % 2 == 1 ? "1" : "0";
            String frame = CallSignal.encode(type, id, state).get(0);
            CallSignal.Packet packet = inbox.read("peer", frame, 0);
            assertEquals(id, packet.id);
            assertEquals(type, packet.type);
            assertEquals(state, packet.payload);
            assertNull(inbox.read("peer", frame, 0));
        }
    }
}
