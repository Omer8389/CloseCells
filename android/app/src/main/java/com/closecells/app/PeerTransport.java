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
    private static final long SESSION_LIFETIME = 5 * 60_000;
    private static final long NEGOTIATION_LIFETIME = 25_000;
    private static boolean initialized;

    interface Listener {
        boolean signal(String peer, List<String> parts);
        void received(String peer, String frame);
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
                if (data == null) closeSession(session);
                else {
                    session.attach(data);
                    session.connection.createOffer(localDescription(session), new MediaConstraints());
                }
            } catch (RuntimeException failure) {
                closeSession(session);
            }
        }
        return false;
    }

    boolean sendExisting(String peer, String frame) {
        Session session = sessions.get(peer);
        if (session == null || !session.open()) return false;
        byte[] bytes = frame.getBytes(StandardCharsets.US_ASCII);
        if (bytes.length > MAX_FRAME) return false;
        try {
            return session.channel.send(new DataChannel.Buffer(ByteBuffer.wrap(bytes), false));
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
        applyDescription(peer, part, PeerSignal.decode(packet.parts));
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
                @Override public void onSetSuccess() { dispatch(session, installed); }
            }, new SessionDescription(type, sdp));
        } catch (RuntimeException invalid) {
            closeSession(session);
        }
    }

    private SdpObserver localDescription(Session session) {
        return new DescriptionObserver(session) {
            @Override public void onCreateSuccess(SessionDescription sdp) {
                dispatch(session, () -> session.connection.setLocalDescription(new DescriptionObserver(session) {
                    @Override public void onSetSuccess() {
                        dispatch(session, () -> {
                            session.localReady = true;
                            if (session.gathered) session.publish();
                            else handler.postDelayed(() -> dispatch(session, session::publish), 3500);
                        });
                    }
                }, sdp));
            }
        };
    }

    private Session newSession(String peer, String id, boolean offerer) {
        if (sessions.size() >= MAX_SESSIONS) return null;
        Session session = new Session(peer, id, offerer);
        try {
            PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(java.util.Collections.singletonList(
                    PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer()));
            config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
            session.connection = factory.createPeerConnection(config, session);
            if (session.connection == null) return null;
            sessions.put(peer, session);
            handler.postDelayed(() -> {
                if (active(session) && !session.open()) closeSession(session);
            }, NEGOTIATION_LIFETIME);
            handler.postDelayed(() -> { if (active(session)) closeSession(session); }, SESSION_LIFETIME);
            return session;
        } catch (RuntimeException unavailable) {
            cooldown.put(peer, SystemClock.elapsedRealtime() + DirectDelivery.CONNECT_MS);
            return null;
        }
    }

    private boolean active(Session session) {
        return !closed && sessions.get(session.peer) == session;
    }

    private void dispatch(Session session, Runnable task) {
        handler.post(() -> {
            if (!active(session)) return;
            try { task.run(); }
            catch (RuntimeException failure) { closeSession(session); }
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

    void reset() {
        for (Session session : new java.util.ArrayList<>(sessions.values())) closeSession(session);
        cooldown.clear();
        assemblies.clear();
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

    private class DescriptionObserver implements SdpObserver {
        final Session session;

        DescriptionObserver(Session session) { this.session = session; }

        @Override public void onCreateSuccess(SessionDescription sdp) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String reason) { dispatch(session, () -> closeSession(session)); }
        @Override public void onSetFailure(String reason) { dispatch(session, () -> closeSession(session)); }
    }

    private final class Session implements PeerConnection.Observer {
        final String peer;
        final String id;
        final boolean offerer;
        final LinkedHashSet<String> candidates = new LinkedHashSet<>();
        PeerConnection connection;
        DataChannel channel;
        boolean localReady;
        boolean gathered;
        boolean published;
        boolean hasAnswer;

        Session(String peer, String id, boolean offerer) {
            this.peer = peer;
            this.id = id;
            this.offerer = offerer;
        }

        boolean open() {
            return channel != null && channel.state() == DataChannel.State.OPEN;
        }

        void publish() {
            if (!localReady || published) return;
            SessionDescription description = connection.getLocalDescription();
            if (description == null) return;
            try {
                // Some native versions include candidates in getLocalDescription already.
                StringBuilder sdp = new StringBuilder();
                for (String line : description.description.split("\\r?\\n")) {
                    if (line.startsWith("a=candidate:")) candidates.add(line);
                    else if (!line.equals("a=end-of-candidates")) sdp.append(line).append("\r\n");
                }
                for (String candidate : candidates) sdp.append(candidate).append("\r\n");
                List<String> parts = PeerSignal.encode(offerer ? "o" : "a", id,
                        PeerSignal.internetSdp(sdp.toString()));
                published = listener.signal(peer, parts);
                if (!published) closeSession(this);
            } catch (IOException noCandidate) {
                if (gathered) closeSession(this);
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
                        if (open()) listener.changed();
                        else if (channel.state() == DataChannel.State.CLOSED) closeSession(Session.this);
                    });
                }
                @Override public void onMessage(DataChannel.Buffer buffer) {
                    if (buffer.binary || buffer.data.remaining() > MAX_FRAME) return;
                    byte[] bytes = new byte[buffer.data.remaining()];
                    buffer.data.get(bytes);
                    String frame = new String(bytes, StandardCharsets.US_ASCII);
                    dispatch(Session.this, () -> listener.received(peer, frame));
                }
            });
            if (open()) listener.changed();
        }

        @Override public void onIceCandidate(IceCandidate candidate) {
            dispatch(this, () -> {
                if (candidates.size() < 48) candidates.add("a=" + candidate.sdp);
            });
        }

        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) {
            if (state == PeerConnection.IceGatheringState.COMPLETE) dispatch(this, () -> {
                gathered = true;
                publish();
            });
        }

        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
            if (state == PeerConnection.IceConnectionState.FAILED || state == PeerConnection.IceConnectionState.CLOSED) {
                dispatch(this, () -> closeSession(this));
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
