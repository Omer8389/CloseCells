package com.closecells.app;

import org.junit.Test;
import java.io.IOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.UUID;

import static org.junit.Assert.*;

public final class PeerSignalTest {
    private static final String WHOLE = "v=0\r\no=- 1 1 IN IP4 192.168.1.3\r\ns=-\r\nt=0 0\r\n"
            + "m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\nc=IN IP4 192.168.1.3\r\n"
            + "a=candidate:1 1 udp 10 192.168.1.3 43210 typ host\r\n"
            + "a=candidate:2 1 udp 20 100.64.1.2 43212 typ host\r\n"
            + "a=candidate:3 1 udp 30 fd00::1 43213 typ host\r\n"
            + "a=candidate:4 1 udp 40 8.8.8.8 43214 typ relay\r\n"
            + "a=candidate:5 1 udp 50 1.1.1.1 43215 typ srflx raddr 192.168.1.3 rport 43210\r\n";

    @Test public void onlyDirectInternetCandidatesAreAdvertised() throws Exception {
        String filtered = PeerSignal.internetSdp(WHOLE);
        assertFalse(filtered.contains("192.168.1.3"));
        assertFalse(filtered.contains("100.64.1.2"));
        assertFalse(filtered.contains("fd00::1"));
        assertFalse(filtered.contains("typ relay"));
        assertTrue(filtered.contains("1.1.1.1 43215 typ srflx"));
        assertThrows(IOException.class, () -> PeerSignal.internetSdp(WHOLE + "m=audio 9 RTP/AVP 0\r\n"));
    }

    @Test public void descriptionCanArriveBeforeAnyPublicCandidate() throws Exception {
        String initial = PeerSignal.initialSdp(WHOLE);
        assertFalse(initial.contains("a=candidate:"));
        String noPublicCandidate = PeerSignal.internetSdp(WHOLE.replace("1.1.1.1 43215", "192.168.1.3 43215"));
        assertEquals(initial, noPublicCandidate);

        String lateCandidate = "0\ncandidate:6 1 udp 50 1.1.1.1 43215 typ srflx raddr 192.168.1.3 rport 1234";
        java.util.List<String> parts = PeerSignal.encode("i3", UUID.randomUUID().toString(), lateCandidate);
        String[] restored = new String[parts.size()];
        for (String part : parts) {
            PeerSignal parsed = PeerSignal.read(part);
            assertEquals("i3", parsed.type);
            restored[parsed.index] = parsed.data;
        }
        PeerSignal.Candidate decoded = PeerSignal.Candidate.read(PeerSignal.decode(restored));
        assertEquals("0", decoded.mid);
        assertEquals("candidate:6 1 udp 50 1.1.1.1 43215 typ srflx", decoded.sdp);
        assertThrows(IOException.class, () -> PeerSignal.Candidate.read(lateCandidate.replace("1.1.1.1", "fd00::1")));
        assertThrows(IOException.class, () -> PeerSignal.Candidate.read(lateCandidate.replace("typ srflx", "typ relay")));
    }

    @Test public void aMobileResponderCanApplyOfferCandidatesAfterPreparingItsAnswer() throws Exception {
        String offer = WHOLE + "a=mid:0\r\n"
                + "a=candidate:6 1 tcp 60 2606:4700::1001 54321 typ host tcptype passive\r\n";
        assertFalse(PeerSignal.hasCandidates(PeerSignal.initialSdp(offer)));
        java.util.List<PeerSignal.Candidate> candidates = PeerSignal.manualOfferCandidates(offer);
        assertEquals(3, candidates.size());
        assertEquals("0", candidates.get(1).mid);
        assertTrue(candidates.get(1).sdp.endsWith("typ srflx raddr 0.0.0.0 rport 9"));
        assertTrue(candidates.get(2).sdp.endsWith("typ host tcptype passive"));
        assertTrue(PeerSignal.manualOfferCandidates(PeerSignal.initialSdp(offer)).isEmpty());
    }

    @Test public void mobileInvitationCombinesLocalDescriptionAndGatheringCallbacks() throws Exception {
        String ipv4 = "candidate:5 1 udp 50 1.1.1.1 43215 typ srflx raddr 192.168.1.3 rport 43210";
        String ipv6 = "candidate:6 1 udp 60 2606:4700::1001 54321 typ srflx raddr fd00::1 rport 43210";
        LinkedHashSet<String> gathered = new LinkedHashSet<>();
        gathered.add(PeerSignal.directInternetCandidate(ipv4));
        gathered.add(PeerSignal.directInternetCandidate(ipv6));
        assertNull(PeerSignal.directInternetCandidate("candidate:7 1 udp 60 100.64.1.3 54321 typ host"));
        assertNull(PeerSignal.directInternetCandidate("candidate:8 1 udp 60 1.1.1.1 54321 typ relay"));

        String sdp = PeerSignal.manualSdp(WHOLE.replace("m=application 9 ", "m=application 43210 "),
                true, gathered);
        assertTrue(sdp.contains("m=application 9 UDP/DTLS/SCTP"));
        assertTrue(sdp.contains("c=IN IP4 0.0.0.0"));
        String maskedIpv4 = "candidate:5 1 udp 50 1.1.1.1 43215 typ srflx raddr 0.0.0.0 rport 9";
        assertTrue(sdp.contains(maskedIpv4));
        assertEquals(sdp.indexOf(maskedIpv4), sdp.lastIndexOf(maskedIpv4));
        assertTrue(sdp.contains("2606:4700::1001 54321 typ srflx raddr :: rport 9"));
        assertFalse(sdp.contains("192.168.1.3"));
        assertFalse(sdp.contains("fd00::1"));
        assertEquals(sdp, PeerSignal.manualSdp(sdp));
    }

    @Test public void wifiInvitationKeepsPublicCandidateMissingFromLocalDescription() throws Exception {
        String snapshot = WHOLE.replaceAll("(?m)^a=candidate:5[^\\r\\n]*\\r\\n", "");
        assertTrue(PeerSignal.directSummary(PeerSignal.manualSdp(snapshot)).startsWith("UDP IPv4 0"));
        String discovered = PeerSignal.directInternetCandidate(
                "candidate:5 1 udp 50 1.1.1.1 43215 typ srflx raddr 192.168.1.3 rport 43210");
        String merged = PeerSignal.manualSdp(snapshot, false, Collections.singleton(discovered));
        assertTrue(PeerSignal.directSummary(merged).startsWith("UDP IPv4 1 · IPv6 0 · Yerel 1"));
        assertTrue(merged.contains("typ srflx raddr 0.0.0.0 rport 9"));
        assertEquals(merged, PeerSignal.manualSdp(merged));
    }

    @Test public void signalChunksFitEncryptedMailboxesAndReassemble() throws Exception {
        long now = 1_800_000_000_000L;
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair sender = generator.generateKeyPair();
        String recipient = PairingLink.fingerprint(generator.generateKeyPair().getPublic());
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        KeyPair encryption = rsa.generateKeyPair();
        String normalized = PeerSignal.internetSdp(WHOLE);
        java.util.List<String> parts = PeerSignal.encode("o", UUID.randomUUID().toString(), normalized);
        String[] restored = new String[parts.size()];
        for (String part : parts) {
            String frame = MessageLink.createSignal(part, sender, recipient, encryption.getPublic(), now);
            assertTrue(frame.length() <= 1200);
            MessageLink link = MessageLink.read(frame, now);
            assertTrue(link.signal);
            PeerSignal decoded = PeerSignal.read(link.open(sender.getPublic(), encryption.getPrivate()));
            restored[decoded.index] = decoded.data;
            assertThrows(IOException.class, () -> MessageLink.read(frame, now + PeerSignal.LIFETIME));
        }
        assertEquals(normalized, PeerSignal.decode(restored));
        MessageLink chat = MessageLink.read(MessageLink.create("Merhaba", sender, recipient,
                encryption.getPublic(), now), now);
        assertFalse(chat.signal);
    }
}
