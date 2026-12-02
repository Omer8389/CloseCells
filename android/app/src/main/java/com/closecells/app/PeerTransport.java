package com.closecells.app;

import android.content.Context;
import android.os.Handler;
import android.os.SystemClock;

import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpReceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// All session state is confined to the service handler. Native callbacks enqueue their results.
final class PeerTransport implements AutoCloseable {
    private static final String CHANNEL = "closecells-messages";
    private static final int MAX_SESSIONS = 12;
    private static final int MAX_FRAME = 1200;
    private static final long IDLE_BEFORE_EVICTION = 5 * 60_000;
    private static final long NEGOTIATION_LIFETIME = 30_000;
    private static final int MAX_CANDIDATES = 24;
    private static boolean initialized;

    interface Listener {
        boolean signal(String peer, List<String> parts);
        void received(String peer, String frame);
        void status(String peer, String message);
        void changed();
    }

    private final Handler handler;
    private final Listener listener;
    private final String self;
    private final PeerConnectionFactory factory;
    private final Map<String, Session> sessions = new HashMap<>();
    private final Map<String, Long> cooldown = new HashMap<>();
    private final Map<String, Packet> assemblies = new LinkedHashMap<>();
    private final Map<String, Long> completed = new LinkedHashMap<>();
    private final Map<String, EarlyCandidates> earlyCandidates = new LinkedHashMap<>();
    private boolean closed;

    PeerTransport(Context context, Handler handler, String self, Listener listener) {
        this.handler = handler;
        this.self = self;
        this.listener = listener;
        if (!initialized) {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                    .builder(context.getApplicationContext()).createInitializationOptions());
            initialized = true;
        }
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory();
    }

    boolean sendOrConnect(String peer, String frame, boolean signalingAvailable) {
        if (closed) return false;
        if (sendExisting(peer, frame)) return true;
        long now = SystemClock.elapsedRealtime();
        cooldown.values().removeIf(expires -> expires <= now);
        if (!signalingAvailable || sessions.containsKey(peer) || cooldown.containsKey(peer)) return false;
        Session session = newSession(peer, UUID.randomUUID().toString(), true);
        if (session != null) {
            try {
                DataChannel data = session.connection.createDataChannel(CHANNEL, new DataChannel.Init());
                if (data == null) fail(session, "P2P veri kanalı açılamadı");
                else {
                    session.attach(data);
                    session.connection.createOffer(localDescription(session), new MediaConstraints());
                }
            } catch (RuntimeException failure) {
                fail(session, "P2P başlatılamadı");
            }
        }
        return false;
    }

    boolean hasOpenChannel(String peer) {
        Session session = sessions.get(peer);
        return session != null && session.open();
    }

    boolean sendExisting(String peer, String frame) {
        Session session = sessions.get(peer);
        if (session == null || !session.open()) return false;
        byte[] bytes = frame.getBytes(StandardCharsets.US_ASCII);
        boolean attachment = frame.startsWith(AttachmentWire.PREFIX);
        if (bytes.length > (attachment ? AttachmentWire.DIRECT_FRAME : MAX_FRAME)) return false;
        try {
            if (attachment && session.channel.bufferedAmount() > 256 * 1024) return false;
            if (!session.channel.send(new DataChannel.Buffer(ByteBuffer.wrap(bytes), false))) return false;
            session.lastActivity = SystemClock.elapsedRealtime();
            return true;
        } catch (RuntimeException failure) {
            closeSession(session);
            return false;
        }
    }

    void receiveSignal(String peer, String payload) throws IOException {
        if (closed || self.equals(peer)) return;
        PeerSignal part = PeerSignal.read(payload);
        long now = SystemClock.elapsedRealtime();
        assemblies.values().removeIf(packet -> packet.expires <= now);
        completed.values().removeIf(expires -> expires <= now);
        earlyCandidates.values().removeIf(batch -> batch.expires <= now);
        String key = peer + "." + part.session + "." + part.type;
        if (completed.containsKey(key)) return;
        Packet packet = assemblies.get(key);
        if (packet == null) {
            if (assemblies.size() == MAX_SESSIONS * 2) assemblies.remove(assemblies.keySet().iterator().next());
            packet = new Packet(part.count, now + PeerSignal.LIFETIME);
            assemblies.put(key, packet);
        }
        if (packet.parts.length != part.count) return;
        if (packet.parts[part.index] != null) {
            if (!part.data.equals(packet.parts[part.index])) assemblies.remove(key);
            return;
        }
        packet.parts[part.index] = part.data;
        if (++packet.received != packet.parts.length) return;
        assemblies.remove(key);
        if (completed.size() == MAX_SESSIONS * 4) completed.remove(completed.keySet().iterator().next());
        completed.put(key, now + PeerSignal.LIFETIME);
        String description = PeerSignal.decode(packet.parts);
        if (part.type.startsWith("i")) {
            addCandidate(peer, part.session, PeerSignal.Candidate.read(description), now);
        } else {
            applyDescription(peer, part, PeerSignal.internetSdp(description));
        }
    }

    private void addCandidate(String peer, String id, PeerSignal.Candidate candidate, long now) {
        Session current = sessions.get(peer);
        if (current != null && current.id.equals(id)) {
            current.addCandidate(candidate);
            return;
        }
        String key = peer + "." + id;
        EarlyCandidates batch = earlyCandidates.get(key);
        if (batch == null) {
            if (earlyCandidates.size() >= MAX_SESSIONS * 2) {
                earlyCandidates.remove(earlyCandidates.keySet().iterator().next());
            }
            batch = new EarlyCandidates(now + PeerSignal.LIFETIME);
            earlyCandidates.put(key, batch);
        }
        if (batch.candidates.size() < MAX_CANDIDATES) batch.candidates.add(candidate);
    }

    private void applyDescription(String peer, PeerSignal part, String sdp) {
        Session current = sessions.get(peer);
        if (part.type.equals("a")) {
            if (current == null || !current.offerer || current.hasAnswer || !current.id.equals(part.session)) return;
            current.hasAnswer = true;
            setRemote(current, SessionDescription.Type.ANSWER, sdp, () -> {});
            return;
        }
        if (current != null) {
            if (current.id.equals(part.session)) return;
            // Resolve simultaneous offers consistently on both devices.
            if (current.offerer && !current.hasAnswer && self.compareTo(peer) < 0) return;
            closeSession(current);
        }
        Session responder = newSession(peer, part.session, false);
        if (responder != null) setRemote(responder, SessionDescription.Type.OFFER, sdp,
                () -> responder.connection.createAnswer(localDescription(responder), new MediaConstraints()));
    }

    private void setRemote(Session session, SessionDescription.Type type, String sdp, Runnable installed) {
        try {
            session.connection.setRemoteDescription(new DescriptionObserver(session) {
                @Override public void onSetSuccess() {
                    dispatch(session, () -> {
                        session.remoteReady = true;
                        for (PeerSignal.Candidate candidate : session.pending) session.addCandidate(candidate);
                        session.pending.clear();
                        listener.status(session.peer, "P2P bağlantı yolu sınanıyor");
                        installed.run();
                    });
                }
            }, new SessionDescription(type, sdp));
        } catch (RuntimeException invalid) {
            fail(session, "P2P bağlantı bilgisi kabul edilmedi");
        }
    }

    private SdpObserver localDescription(Session session) {
        return new DescriptionObserver(session) {
            @Override public void onCreateSuccess(SessionDescription sdp) {
                dispatch(session, () -> session.connection.setLocalDescription(new DescriptionObserver(session) {
                    @Override public void onSetSuccess() {
                        dispatch(session, () -> session.publishDescription(sdp.description));
                    }
                }, sdp));
            }
        };
    }

    private Session newSession(String peer, String id, boolean offerer) {
        if (sessions.size() >= MAX_SESSIONS && !evictIdleSession()) return null;
        Session session = new Session(peer, id, offerer);
        try {
            PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(Arrays.asList(
                    PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
                    PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()));
            config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            session.connection = factory.createPeerConnection(config, session);
            if (session.connection == null) {
                listener.status(peer, "P2P bağlantısı başlatılamadı");
                cooldown.put(peer, SystemClock.elapsedRealtime() + DirectDelivery.CONNECT_MS);
                return null;
            }
            sessions.put(peer, session);
            EarlyCandidates batch = earlyCandidates.remove(peer + "." + id);
            if (batch != null && batch.expires > SystemClock.elapsedRealtime()) {
                session.pending.addAll(batch.candidates);
            }
            listener.status(peer, "P2P bağlantısı kuruluyor");
            handler.postDelayed(() -> {
                if (active(session) && !session.open()) {
                    fail(session, session.timeoutStatus());
                }
            }, NEGOTIATION_LIFETIME);
            return session;
        } catch (RuntimeException unavailable) {
            cooldown.put(peer, SystemClock.elapsedRealtime() + DirectDelivery.CONNECT_MS);
            listener.status(peer, "P2P bağlantısı başlatılamadı");
            return null;
        }
    }

    private boolean active(Session session) {
        return !closed && sessions.get(session.peer) == session;
    }

    boolean isNegotiating() {
        return sessions.values().stream().anyMatch(session -> !session.open());
    }

    private void dispatch(Session session, Runnable task) {
        handler.post(() -> {
            if (!active(session)) return;
            try { task.run(); }
            catch (RuntimeException failure) { fail(session, "P2P bağlantısı kesildi"); }
        });
    }

    private void closeSession(Session session) {
        if (sessions.get(session.peer) != session) return;
        sessions.remove(session.peer);
        if (session.channel != null) {
            session.channel.unregisterObserver();
            session.channel.close();
            session.channel.dispose();
        }
        session.connection.dispose();
        cooldown.put(session.peer, SystemClock.elapsedRealtime() + DirectDelivery.CONNECT_MS);
        listener.changed();
    }

    private void fail(Session session, String reason) {
        if (!active(session)) return;
        listener.status(session.peer, reason);
        closeSession(session);
    }

    private boolean evictIdleSession() {
        long cutoff = SystemClock.elapsedRealtime() - IDLE_BEFORE_EVICTION;
        Session oldest = null;
        for (Session session : sessions.values()) {
            if (session.open() && session.lastActivity <= cutoff
                    && (oldest == null || session.lastActivity < oldest.lastActivity)) {
                oldest = session;
            }
        }
        if (oldest == null) return false;
        fail(oldest, "Boştaki P2P bağlantısı kapandı");
        return true;
    }

    void pauseSignaling() {
        for (Session session : new ArrayList<>(sessions.values())) {
            if (!session.open()) {
                fail(session, "Yeni P2P bağlantısı için HTTPS aktarımını aç");
                cooldown.remove(session.peer);
            }
        }
        assemblies.clear();
        earlyCandidates.clear();
    }

    void reset() {
        for (Session session : new ArrayList<>(sessions.values())) {
            if (!closed) listener.status(session.peer, "Ağ değişti · P2P yeniden kurulacak");
            closeSession(session);
        }
        cooldown.clear();
        assemblies.clear();
        earlyCandidates.clear();
    }

    @Override public void close() {
        closed = true;
        reset();
        completed.clear();
        factory.dispose();
    }

    private static final class Packet {
        final String[] parts;
        final long expires;
        int received;

        Packet(int count, long expires) {
            parts = new String[count];
            this.expires = expires;
        }
    }

    private static final class EarlyCandidates {
        final List<PeerSignal.Candidate> candidates = new ArrayList<>();
        final long expires;

        EarlyCandidates(long expires) { this.expires = expires; }
    }

    private class DescriptionObserver implements SdpObserver {
        final Session session;

        DescriptionObserver(Session session) { this.session = session; }

        @Override public void onCreateSuccess(SessionDescription sdp) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String reason) {
            dispatch(session, () -> fail(session, "P2P bağlantı bilgisi oluşturulamadı"));
        }
        @Override public void onSetFailure(String reason) {
            dispatch(session, () -> fail(session, "P2P bağlantı bilgisi kabul edilmedi"));
        }
    }

    private final class Session implements PeerConnection.Observer {
        final String peer;
        final String id;
        final boolean offerer;
        final LinkedHashSet<String> candidates = new LinkedHashSet<>();
        final List<PeerSignal.Candidate> pending = new ArrayList<>();
        PeerConnection connection;
        DataChannel channel;
        boolean published;
        boolean hasAnswer;
        boolean remoteReady;
        int sentCandidates;
        int receivedCandidates;
        long lastActivity = SystemClock.elapsedRealtime();

        Session(String peer, String id, boolean offerer) {
            this.peer = peer;
            this.id = id;
            this.offerer = offerer;
        }

        boolean open() {
            return channel != null && channel.state() == DataChannel.State.OPEN;
        }

        String timeoutStatus() {
            if (offerer && !hasAnswer) return "P2P karşı telefondan yanıt alamadı";
            if (sentCandidates == 0 && receivedCandidates == 0) return "P2P için uygun internet adresi bulunamadı";
            return "P2P bağlantısı zaman aşımına uğradı";
        }

        void publishDescription(String description) {
            if (published) return;
            try {
                published = listener.signal(peer, PeerSignal.encode(offerer ? "o" : "a", id,
                        PeerSignal.initialSdp(description)));
                if (!published) {
                    fail(this, "P2P bağlantı bilgisi gönderilemedi");
                    return;
                }
                if (offerer && !remoteReady) listener.status(peer, "P2P karşı telefonun yanıtını bekliyor");
                for (String candidate : candidates) publishCandidate(candidate);
            } catch (IOException invalid) {
                fail(this, "P2P bağlantı bilgisi oluşturulamadı");
            }
        }

        void publishCandidate(String candidate) throws IOException {
            if (sentCandidates >= MAX_CANDIDATES) return;
            if (listener.signal(peer, PeerSignal.encode("i" + sentCandidates, id, candidate))) sentCandidates++;
        }

        void addCandidate(PeerSignal.Candidate candidate) {
            if (!remoteReady) {
                if (pending.size() < MAX_CANDIDATES) pending.add(candidate);
            } else if (receivedCandidates < MAX_CANDIDATES) {
                connection.addIceCandidate(new IceCandidate(candidate.mid, 0, candidate.sdp));
                receivedCandidates++;
            }
        }

        void attach(DataChannel data) {
            if (channel != null || !CHANNEL.equals(data.label())) {
                data.close();
                data.dispose();
                return;
            }
            channel = data;
            channel.registerObserver(new DataChannel.Observer() {
                @Override public void onBufferedAmountChange(long amount) {}
                @Override public void onStateChange() {
                    dispatch(Session.this, () -> {
                        if (open()) {
                            listener.status(peer, "P2P bağlı");
                            listener.changed();
                        } else if (channel.state() == DataChannel.State.CLOSED) {
                            fail(Session.this, "P2P veri kanalı kapandı");
                        }
                    });
                }
                @Override public void onMessage(DataChannel.Buffer buffer) {
                    if (buffer.binary || buffer.data.remaining() > AttachmentWire.DIRECT_FRAME) return;
                    byte[] bytes = new byte[buffer.data.remaining()];
                    buffer.data.get(bytes);
                    String frame = new String(bytes, StandardCharsets.US_ASCII);
                    if (bytes.length <= MAX_FRAME || frame.startsWith(AttachmentWire.PREFIX)) {
                        dispatch(Session.this, () -> {
                            lastActivity = SystemClock.elapsedRealtime();
                            listener.received(peer, frame);
                        });
                    }
                }
            });
            if (open()) {
                listener.status(peer, "P2P bağlı");
                listener.changed();
            }
        }

        @Override public void onIceCandidate(IceCandidate candidate) {
            dispatch(this, () -> {
                String sanitized = PeerSignal.publicCandidate(candidate.sdp);
                if (sanitized == null || !PeerSignal.validMid(candidate.sdpMid)) return;
                String part = candidate.sdpMid + "\n" + sanitized;
                if (candidates.size() >= MAX_CANDIDATES || !candidates.add(part) || !published) return;
                try { publishCandidate(part); }
                catch (IOException failure) { fail(this, "P2P internet adresi gönderilemedi"); }
            });
        }

        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) {}

        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
            if (state == PeerConnection.IceConnectionState.FAILED || state == PeerConnection.IceConnectionState.CLOSED) {
                dispatch(this, () -> fail(this, state == PeerConnection.IceConnectionState.FAILED
                        ? "P2P için doğrudan ağ yolu bulunamadı" : "P2P bağlantısı kapandı"));
            }
        }

        @Override public void onDataChannel(DataChannel data) {
            handler.post(() -> {
                if (active(this)) attach(data);
                else data.dispose();
            });
        }
        @Override public void onSignalingChange(PeerConnection.SignalingState state) {}
        @Override public void onIceConnectionReceivingChange(boolean receiving) {}
        @Override public void onIceCandidatesRemoved(IceCandidate[] removed) {}
        @Override public void onAddStream(MediaStream stream) {}
        @Override public void onRemoveStream(MediaStream stream) {}
        @Override public void onRenegotiationNeeded() {}
        @Override public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {}
    }
}
