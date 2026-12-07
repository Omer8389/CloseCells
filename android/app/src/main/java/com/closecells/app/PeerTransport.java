package com.closecells.app;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.SystemClock;

import org.webrtc.DataChannel;
import org.webrtc.IceCandidate;
import org.webrtc.IceCandidateErrorEvent;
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
import java.util.Collections;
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
    private static final long MANUAL_GATHERING_TIMEOUT = 20_000;
    private static final long MANUAL_NEGOTIATION_TIMEOUT = 45_000;
    private static final String NO_DIRECT_ROUTE = "P2P için doğrudan ağ yolu bulunamadı";
    private static final String NO_MOBILE_ADDRESS =
            "İki telefon da doğrudan erişilebilen bir ağ adresi bulamadı.";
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
    private final ConnectivityManager connectivity;
    private final boolean manual;
    private final Map<String, Session> sessions = new HashMap<>();
    private final Map<String, Long> cooldown = new HashMap<>();
    private final Map<String, Packet> assemblies = new LinkedHashMap<>();
    private final Map<String, Long> completed = new LinkedHashMap<>();
    private final Map<String, EarlyCandidates> earlyCandidates = new LinkedHashMap<>();
    private boolean closed;
    private String manualDiagnostic = "";

    interface Invitation {
        void ready(String description);
        void failed(String reason);
    }

    PeerTransport(Context context, Handler handler, String self, Listener listener, boolean manual) {
        this.manual = manual;
        this.handler = handler;
        this.self = self;
        this.listener = listener;
        connectivity = context.getSystemService(ConnectivityManager.class);
        initialize(context);
        factory = PeerConnectionFactory.builder().createPeerConnectionFactory();
    }

    static void initialize(Context context) {
        if (!initialized) {
            PeerConnectionFactory.initialize(PeerConnectionFactory.InitializationOptions
                    .builder(context.getApplicationContext()).createInitializationOptions());
            initialized = true;
        }
    }

    boolean sendOrConnect(String peer, String frame, boolean signalingAvailable) {
        if (closed) return false;
        if (sendExisting(peer, frame)) return true;
        if (manual) return false;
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

    boolean beginInvitation(String peer, String id, long remaining, String offer, Invitation invitation) {
        if (!manual || closed || remaining <= 0 || sessions.containsKey(peer)) return false;
        boolean offerer = offer == null;
        Session session = newSession(peer, id, offerer);
        if (session == null) return false;
        session.invitation = invitation;
        session.remoteHasCandidates = offer != null && PeerSignal.hasCandidates(offer);
        if (offer != null) session.remoteSummary = PeerSignal.directSummary(offer);
        session.updateDiagnostic();
        session.invitationExpiry = () -> {
            if (active(session) && !session.open()) fail(session, "P2P davetinin süresi doldu.");
        };
        handler.postDelayed(session.invitationExpiry, remaining);
        try {
            if (offerer) {
                DataChannel data = session.connection.createDataChannel(CHANNEL, new DataChannel.Init());
                if (data == null) {
                    fail(session, "P2P veri kanalı açılamadı.");
                    return true;
                }
                session.attach(data);
                session.connection.createOffer(localDescription(session), new MediaConstraints());
            } else {
                session.deferredOfferCandidates = PeerSignal.manualOfferCandidates(offer);
                setRemote(session, SessionDescription.Type.OFFER, PeerSignal.initialSdp(offer),
                        () -> session.connection.createAnswer(localDescription(session), new MediaConstraints()));
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            android.util.Log.w("CloseCells", "P2P invitation setup failed", failure);
            fail(session, "P2P daveti hazırlanamadı.");
        }
        return true;
    }

    boolean applyInvitationAnswer(String key, String id, String peer, String answer) throws IOException {
        Session session = sessions.get(key);
        if (!manual || session == null || !session.offerer || !session.published
                || session.hasAnswer || !session.id.equals(id)) return false;
        session.remoteSummary = PeerSignal.directSummary(answer);
        session.updateDiagnostic();
        if (!session.localHasCandidates && !PeerSignal.hasCandidates(answer)) {
            fail(session, NO_MOBILE_ADDRESS);
            throw new IOException(NO_MOBILE_ADDRESS);
        }
        Session previous = sessions.get(peer);
        if (previous != null) closeSession(previous);
        sessions.remove(key);
        session.peer = peer;
        sessions.put(peer, session);
        session.hasAnswer = true;
        session.checkSummary = "Karşı telefonun yanıtı işleniyor";
        session.updateDiagnostic();
        listener.status(peer, "P2P bağlantısı kuruluyor");
        setRemote(session, SessionDescription.Type.ANSWER, answer, () -> {});
        handler.postDelayed(() -> {
            if (active(session) && !session.open()) fail(session, session.directFailure());
        }, MANUAL_NEGOTIATION_TIMEOUT);
        return true;
    }

    boolean hasInvitation(String peer, String id) {
        Session session = sessions.get(peer);
        return session != null && session.id.equals(id);
    }

    boolean anyOpenChannel() {
        return sessions.values().stream().anyMatch(Session::open);
    }

    void cancelInvitation(String peer) {
        Session session = sessions.get(peer);
        if (session != null) fail(session, "P2P daveti kapatıldı.");
    }

    void cancelPendingInvitations() {
        for (Session session : new ArrayList<>(sessions.values())) {
            if (!session.open()) fail(session, "P2P daveti kapatıldı.");
        }
    }

    boolean hasOpenChannel(String peer) {
        Session session = sessions.get(peer);
        return session != null && session.open();
    }

    boolean anyEstablishedDataChannel() {
        // An open data channel can recover from a temporary ICE interruption.
        return sessions.values().stream().anyMatch(session -> session.everOpened && session.hasOpenDataChannel());
    }

    boolean sendExisting(String peer, String frame) {
        Session session = sessions.get(peer);
        if (session == null || !session.open()) return false;
        byte[] bytes = frame.getBytes(StandardCharsets.US_ASCII);
        boolean attachment = AttachmentWire.isFrame(frame);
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
        if (closed || manual || self.equals(peer)) return;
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
                        dispatch(session, () -> {
                            if (manual) {
                                session.localReady = true;
                                if (session.connection.iceGatheringState() == PeerConnection.IceGatheringState.COMPLETE) {
                                    session.publishInvitation();
                                } else {
                                    handler.postDelayed(() -> dispatch(session, session::publishInvitation),
                                            MANUAL_GATHERING_TIMEOUT);
                                }
                            } else {
                                session.publishDescription(sdp.description);
                            }
                        });
                    }
                }, sdp));
            }
        };
    }

    private boolean activeNetworkIsCellular(Network network) {
        NetworkCapabilities capabilities = network == null ? null : connectivity.getNetworkCapabilities(network);
        return capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN);
    }

    static boolean waitAfterIceFailure(boolean manual, boolean everOpened) {
        return manual && !everOpened;
    }

    static PeerConnection.RTCConfiguration connectionConfig(boolean manual) {
        List<PeerConnection.IceServer> servers = new ArrayList<>(Arrays.asList(
                PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()));
        if (manual) servers.add(PeerConnection.IceServer.builder("stun:stun.cloudflare.com:53").createIceServer());
        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(servers);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        if (manual) config.tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED;
        // Also gather on ports routed by Android when binding to a specific adapter fails.
        config.enableIceGatheringOnAnyAddressPorts = manual;
        return config;
    }

    private Session newSession(String peer, String id, boolean offerer) {
        if (sessions.size() >= MAX_SESSIONS && !evictIdleSession()) return null;
        try {
            Network network = manual && connectivity != null ? connectivity.getActiveNetwork() : null;
            Session session = new Session(peer, id, offerer, network, activeNetworkIsCellular(network));
            session.connection = factory.createPeerConnection(connectionConfig(manual), session);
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
            if (!manual) handler.postDelayed(() -> {
                if (active(session) && !session.open()) {
                    fail(session, session.timeoutStatus());
                }
            }, NEGOTIATION_LIFETIME);
            return session;
        } catch (RuntimeException | LinkageError unavailable) {
            android.util.Log.w("CloseCells", "P2P peer setup failed", unavailable);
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
            catch (RuntimeException | LinkageError failure) {
                android.util.Log.w("CloseCells", "P2P callback failed", failure);
                fail(session, "P2P bağlantısı kesildi");
            }
        });
    }

    private void closeSession(Session session) {
        if (sessions.get(session.peer) != session) return;
        sessions.remove(session.peer);
        if (session.invitationExpiry != null) handler.removeCallbacks(session.invitationExpiry);
        session.invitation = null;
        if (session.channel != null) {
            try {
                session.channel.unregisterObserver();
                session.channel.dispose();
            } catch (RuntimeException | LinkageError failure) {
                android.util.Log.w("CloseCells", "P2P channel release failed", failure);
            }
        }
        try {
            session.connection.dispose();
        } catch (RuntimeException | LinkageError failure) {
            android.util.Log.w("CloseCells", "P2P connection release failed", failure);
        }
        cooldown.put(session.peer, SystemClock.elapsedRealtime() + DirectDelivery.CONNECT_MS);
        listener.changed();
    }

    private void fail(Session session, String reason) {
        if (!active(session)) return;
        listener.status(session.peer, reason);
        Invitation invitation = session.invitation;
        session.invitation = null;
        closeSession(session);
        if (invitation != null) invitation.failed(reason);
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

    String manualDiagnostic() { return manualDiagnostic; }

    void defaultNetworkChanged(Network network) {
        if (!manual || closed || network == null) return;
        for (Session session : new ArrayList<>(sessions.values())) {
            // The callback can reach the handler after an invite has already used the new network.
            if (session.everOpened || session.open() || network.equals(session.startedOn)) continue;
            fail(session, "Bağlantı hazırlanırken ağ değişti. Yeni P2P daveti oluştur.");
        }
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
        String peer;
        final String id;
        final boolean offerer;
        final Network startedOn;
        final boolean cellular;
        final LinkedHashSet<String> candidates = new LinkedHashSet<>();
        final List<PeerSignal.Candidate> pending = new ArrayList<>();
        List<PeerSignal.Candidate> deferredOfferCandidates = Collections.emptyList();
        PeerConnection connection;
        DataChannel channel;
        boolean published;
        boolean localReady;
        Invitation invitation;
        Runnable invitationExpiry;
        boolean remoteHasCandidates;
        boolean localHasCandidates;
        boolean everOpened;
        String localSummary = "Adresler toplanıyor";
        String remoteSummary = "Adresler bekleniyor";
        String checkSummary = "Hazırlanıyor";
        int stunErrorCode;
        String stunErrorReason = "";
        int discoveredCandidates;
        boolean hasAnswer;
        boolean remoteReady;
        int sentCandidates;
        int receivedCandidates;
        long lastActivity = SystemClock.elapsedRealtime();

        Session(String peer, String id, boolean offerer, Network startedOn, boolean cellular) {
            this.peer = peer;
            this.id = id;
            this.offerer = offerer;
            this.startedOn = startedOn;
            this.cellular = cellular;
        }

        void updateDiagnostic() {
            if (!manual) return;
            manualDiagnostic = "Bu telefon (" + (cellular ? "mobil veri" : "Wi-Fi veya diğer ağ") + "): "
                    + localSummary + "\nKarşı telefon: " + remoteSummary + "\nBağlantı aşaması: " + checkSummary;
            if (cellular && !everOpened) {
                manualDiagnostic += "\nWebRTC'nin topladığı aday sayısı: " + discoveredCandidates;
            }
            if (stunErrorCode != 0 && !everOpened) {
                manualDiagnostic += "\nSon STUN adres keşfi hatası: " + stunErrorCode + stunErrorReason;
            }
        }

        void reportOpen() {
            everOpened = true;
            checkSummary = "Veri kanalı açık";
            updateDiagnostic();
            listener.status(peer, "P2P bağlı");
        }

        String directFailure() {
            if (cellular && published && !localHasCandidates) {
                return "Bu telefonda paylaşılabilir mobil ağ adresi bulunamadı.";
            }
            return NO_DIRECT_ROUTE;
        }

        boolean open() {
            return hasOpenDataChannel() && (!manual || iceConnected());
        }

        private boolean hasOpenDataChannel() {
            return channel != null && channel.state() == DataChannel.State.OPEN;
        }

        private boolean iceConnected() {
            PeerConnection.IceConnectionState state = connection.iceConnectionState();
            return state == PeerConnection.IceConnectionState.CONNECTED
                    || state == PeerConnection.IceConnectionState.COMPLETED;
        }

        void publishInvitation() {
            if (!localReady || published || invitation == null) return;
            try {
                SessionDescription description = connection.getLocalDescription();
                if (description == null) throw new IOException();
                String sdp = PeerSignal.manualSdp(description.description, cellular, candidates);
                localSummary = PeerSignal.directSummary(sdp);
                updateDiagnostic();
                localHasCandidates = PeerSignal.hasCandidates(sdp);
                // ICE can discover the other address from an incoming connectivity check.
                if (!offerer && !localHasCandidates && !remoteHasCandidates) {
                    fail(this, NO_MOBILE_ADDRESS);
                    return;
                }
                published = true;
                checkSummary = offerer ? "Davet hazır, karşı telefonun yanıtı bekleniyor"
                        : "Yanıt hazır, karşı telefonun açması bekleniyor";
                updateDiagnostic();
                Invitation callback = invitation;
                invitation = null;
                callback.ready(sdp);
                // Do not start checks against the offer before handing off the answer packet.
                if (active(this)) {
                    for (PeerSignal.Candidate candidate : deferredOfferCandidates) addCandidate(candidate);
                    deferredOfferCandidates = Collections.emptyList();
                }
            } catch (IOException unavailable) {
                fail(this, "P2P için uygun ağ adresi bulunamadı.");
            }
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
                            reportOpen();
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
                    if (bytes.length <= MAX_FRAME || AttachmentWire.isFrame(frame)) {
                        dispatch(Session.this, () -> {
                            lastActivity = SystemClock.elapsedRealtime();
                            listener.received(peer, frame);
                        });
                    }
                }
            });
            if (open()) {
                reportOpen();
                listener.changed();
            }
        }

        @Override public void onIceCandidate(IceCandidate candidate) {
            if (manual) {
                if (candidate != null && candidate.sdpMLineIndex == 0) dispatch(this, () -> {
                    if (published || candidate.sdp == null) return;
                    discoveredCandidates++;
                    if (candidates.size() >= MAX_CANDIDATES) return;
                    String endpoint = PeerSignal.directInternetCandidate(candidate.sdp);
                    if (endpoint != null) candidates.add(endpoint);
                });
                return;
            }
            dispatch(this, () -> {
                String sanitized = PeerSignal.publicCandidate(candidate.sdp);
                if (sanitized == null || !PeerSignal.validMid(candidate.sdpMid)) return;
                String part = candidate.sdpMid + "\n" + sanitized;
                if (candidates.size() >= MAX_CANDIDATES || !candidates.add(part) || !published) return;
                try { publishCandidate(part); }
                catch (IOException failure) { fail(this, "P2P internet adresi gönderilemedi"); }
            });
        }

        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) {
            if (manual && state == PeerConnection.IceGatheringState.COMPLETE) {
                dispatch(this, this::publishInvitation);
            }
        }

        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {
            if (state == PeerConnection.IceConnectionState.FAILED || state == PeerConnection.IceConnectionState.CLOSED) {
                dispatch(this, () -> {
                    boolean failed = state == PeerConnection.IceConnectionState.FAILED;
                    if (failed && waitAfterIceFailure(manual, everOpened)) {
                        // The invitation or negotiation deadline still owns the final timeout.
                        checkSummary = !published ? "Adresler toplanıyor"
                                : hasAnswer ? "Doğrudan ağ yolu yeniden bekleniyor"
                                : "Karşı telefonun bağlantı denemesi bekleniyor";
                        updateDiagnostic();
                        return;
                    }
                    if (manual) {
                        checkSummary = failed ? "Doğrudan ağ yolu açılamadı" : "Ağ yolu kapandı";
                        updateDiagnostic();
                    }
                    fail(this, failed ? directFailure() : "P2P bağlantısı kapandı");
                });
            } else if (manual) {
                dispatch(this, () -> manualIceChanged(state));
            }
        }

        private void manualIceChanged(PeerConnection.IceConnectionState state) {
            switch (state) {
                case CHECKING:
                    checkSummary = "Doğrudan ağ yolları sınanıyor";
                    break;
                case CONNECTED:
                case COMPLETED:
                    if (open()) reportOpen();
                    else checkSummary = "Ağ yolu bulundu, veri kanalı bekleniyor";
                    break;
                case DISCONNECTED:
                    checkSummary = "Ağ yolu kesildi, yeniden deneniyor";
                    listener.status(peer, "P2P bağlantısı bekleniyor");
                    break;
                default:
                    return;
            }
            updateDiagnostic();
            listener.changed();
        }

        @Override public void onDataChannel(DataChannel data) {
            handler.post(() -> {
                if (active(this)) attach(data);
                else data.dispose();
            });
        }
        @Override public void onSignalingChange(PeerConnection.SignalingState state) {}
        @Override public void onIceConnectionReceivingChange(boolean receiving) {}
        @Override public void onIceCandidateError(IceCandidateErrorEvent event) {
            if (manual && event != null) dispatch(this, () -> {
                if (everOpened) return;
                stunErrorCode = event.errorCode;
                String reason = event.errorText == null ? "" : event.errorText;
                if (reason.contains("host lookup")) stunErrorReason = " · sunucu adı çözümlenemedi";
                else if (reason.contains("timed out")) stunErrorReason = " · sunucuya istek zaman aşımına uğradı";
                else stunErrorReason = "";
                updateDiagnostic();
            });
        }
        @Override public void onIceCandidatesRemoved(IceCandidate[] removed) {
            if (manual && removed != null) dispatch(this, () -> {
                if (published) return;
                for (IceCandidate candidate : removed) {
                    if (candidate != null && candidate.sdpMLineIndex == 0 && candidate.sdp != null) {
                        candidates.remove(PeerSignal.directInternetCandidate(candidate.sdp));
                    }
                }
            });
        }
        @Override public void onAddStream(MediaStream stream) {}
        @Override public void onRemoveStream(MediaStream stream) {}
        @Override public void onRenegotiationNeeded() {}
        @Override public void onAddTrack(RtpReceiver receiver, MediaStream[] streams) {}
    }
}
