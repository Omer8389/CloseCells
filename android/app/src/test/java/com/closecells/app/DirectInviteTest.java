package com.closecells.app;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;

import static org.junit.Assert.*;

public final class DirectInviteTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long DEADLINE = NOW + DirectInvite.LIFETIME;
    private static final String SDP = "v=0\r\no=- 1 1 IN IP4 192.168.1.3\r\ns=-\r\nt=0 0\r\n"
            + "m=application 9 UDP/DTLS/SCTP webrtc-datachannel\r\n"
            + "a=candidate:1 1 udp 10 192.168.1.3 43210 typ host\r\n"
            + "a=candidate:2 1 udp 20 1.1.1.1 43211 typ relay raddr 192.168.1.3\r\n";
    private static KeyPair sender;
    private static KeyPair responder;
    private static KeyPair rsa;

    @BeforeClass public static void makeKeys() throws Exception {
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(new ECGenParameterSpec("secp256r1"));
        sender = ec.generateKeyPair();
        responder = ec.generateKeyPair();
        KeyPairGenerator message = KeyPairGenerator.getInstance("RSA");
        message.initialize(2048);
        rsa = message.generateKeyPair();
    }

    private static String offer() throws Exception {
        return DirectInvite.create(PairingLink.newInvite("Gönderen", sender, NOW, rsa.getPublic()),
                DEADLINE, SDP, sender);
    }

    @Test public void aReplyIsBoundToTheOriginalSignedInvite() throws Exception {
        DirectInvite offer = DirectInvite.read(offer(), NOW);
        String identity = PairingLink.respond(offer.identity, "Alıcı", responder, rsa.getPublic());
        DirectInvite answer = DirectInvite.read(DirectInvite.create(identity, DEADLINE, SDP, responder), NOW);
        assertTrue(offer.offer());
        assertFalse(answer.offer());
        assertTrue(answer.answers(offer));
        assertFalse(answer.answers(DirectInvite.read(offer(), NOW)));
        assertEquals(PairingLink.fingerprint(responder.getPublic()), answer.identity.fingerprint);
        assertThrows(IOException.class, () -> DirectInvite.read(offer(), DEADLINE));
    }

    @Test public void modifiedSignedSdpAndMismatchedKeysAreRejected() throws Exception {
        String wire = offer();
        int dot = wire.lastIndexOf('.');
        byte[] payload = Base64.getUrlDecoder().decode(wire.substring(DirectInvite.PREFIX.length(), dot));
        payload[payload.length - 5] ^= 1;
        String altered = DirectInvite.PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(payload)
                + wire.substring(dot);
        assertThrows(IOException.class, () -> DirectInvite.read(altered, NOW));
        String identity = PairingLink.newInvite("Gönderen", sender, NOW, rsa.getPublic());
        assertThrows(IOException.class,
                () -> DirectInvite.read(DirectInvite.create(identity, DEADLINE, SDP, responder), NOW));
    }

    @Test public void manualInvitationsKeepLocalCandidatesWithoutPermittingRelays() throws Exception {
        DirectInvite invite = DirectInvite.read(offer(), NOW);
        assertTrue(invite.sdp.contains("192.168.1.3 43210 typ host"));
        assertFalse(invite.sdp.contains("typ relay"));
        assertFalse(PeerSignal.internetSdp(SDP).contains("192.168.1.3"));
        assertThrows(IOException.class, () -> PeerSignal.manualSdp(SDP.replace("typ host", "typ relay")));
    }

    @Test public void cellularPacketsCanBeSignedWithNoPublicEndpoint() throws Exception {
        String mobile = PeerSignal.manualSdp(SDP, true);
        assertFalse(PeerSignal.hasCandidates(mobile));
        DirectInvite regularOffer = DirectInvite.read(offer(), NOW);
        String identity = PairingLink.respond(regularOffer.identity, "Alıcı", responder, rsa.getPublic());
        DirectInvite answer = DirectInvite.read(DirectInvite.create(identity, DEADLINE, mobile, responder), NOW);
        assertTrue(answer.answers(regularOffer));
        assertFalse(PeerSignal.hasCandidates(answer.sdp));
    }

    @Test public void cellularPacketsKeepPublicIpv4AndIpv6Endpoints() throws Exception {
        String endpoints = "a=candidate:3 1 udp 10 100.64.1.5 49152 typ host\r\n"
                + "a=candidate:4 1 udp 10 1.1.1.1 49153 typ srflx raddr 100.64.1.5 rport 49152\r\n"
                + "a=candidate:5 1 udp 10 2606:4700::1001 49154 typ host\r\n";
        String mobile = PeerSignal.manualSdp(SDP + endpoints, true);
        assertTrue(PeerSignal.hasCandidates(mobile));
        assertTrue(mobile.contains("1.1.1.1 49153 typ srflx"));
        assertTrue(mobile.contains("2606:4700::1001 49154 typ host"));
        assertFalse(mobile.contains("192.168.1.3"));
        assertFalse(mobile.contains("100.64.1.5"));
        assertFalse(mobile.contains("typ relay"));
        assertEquals(mobile, PeerSignal.manualSdp(mobile));
    }

    @Test public void manualInvitationsKeepPublicTcpHostCandidates() throws Exception {
        String endpoints = "a=candidate:6 1 tcp 80 1.1.1.1 9 typ host tcptype active generation 0\r\n"
                + "a=candidate:7 1 tcp 70 2606:4700::1001 49000 typ host tcptype passive\r\n"
                + "a=candidate:8 1 tcp 60 192.168.1.4 49000 typ host tcptype passive\r\n"
                + "a=candidate:9 1 tcp 50 1.1.1.1 49000 typ relay tcptype passive\r\n"
                + "a=candidate:10 1 tcp 40 1.1.1.1 49000 typ host tcptype active\r\n"
                + "a=candidate:11 1 tcp 30 1.1.1.1 49001 typ host\r\n";
        String mobile = PeerSignal.manualSdp(SDP + endpoints, true);
        assertTrue(mobile.contains("1.1.1.1 9 typ host tcptype active"));
        assertTrue(mobile.contains("2606:4700::1001 49000 typ host tcptype passive"));
        for (int index = 8; index <= 11; index++) {
            assertFalse(mobile.contains("a=candidate:" + index + " "));
        }
        assertFalse(PeerSignal.internetSdp(SDP + endpoints).contains(" tcptype "));
        assertEquals("UDP IPv4 0 · IPv6 0 · Yerel 0 · TCP 2 (1 dinleyen)", PeerSignal.directSummary(mobile));

        String identity = PairingLink.newInvite("Gönderen", sender, NOW, rsa.getPublic());
        assertEquals(mobile, DirectInvite.read(DirectInvite.create(identity, DEADLINE, mobile, sender), NOW).sdp);
    }
}
