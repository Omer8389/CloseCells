package com.closecells.app;

import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import org.webrtc.PeerConnection;
import org.webrtc.VideoSink;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class Calls {
    private static final String TAG = "CloseCellsCalls";
    static final long RING_MS = 45_000;
    private static final long CONNECT_MS = 35_000;
    private static final int MAX_CANDIDATES = 24;

    enum Stage { RINGING, CONNECTING, CONNECTED, RECONNECTING, ENDED }

    enum RingEnd {
        TIMEOUT("timeout"), DECLINED("declined"), HUNG_UP("1");

        final String payload;

        RingEnd(String payload) { this.payload = payload; }

        static RingEnd read(String payload) {
            if (TIMEOUT.payload.equals(payload)) return TIMEOUT;
            if (DECLINED.payload.equals(payload)) return DECLINED;
            return HUNG_UP;
        }

        boolean isMissed(Stage stage, boolean outgoing, boolean remote) {
            return stage == Stage.RINGING
                    && (this == TIMEOUT || (this == HUNG_UP && remote && !outgoing));
        }
    }

    interface Route {
        boolean signal(String peer, List<String> frames, boolean direct);
        void prepareCapture(Call call);
        void releaseCapture();
        void screenCapture(boolean active);
        PeerConnection.IceServer turnServer();
        void changed(Call call, String reason);
        void controlsChanged(Call call, String message);
    }

    static final class Call {
        final String id;
        final String peer;
        final boolean video;
        final boolean outgoing;
        final boolean direct;
        Stage stage = Stage.RINGING;
        long connectedAt = -1;
        CallMediaRoute mediaRoute = CallMediaRoute.UNKNOWN;
        boolean muted;
        boolean missed;
        boolean screenSharing;
        boolean keepPreviewWhileSharing;
        boolean remoteScreenSharing;
        boolean dualVideo;
        boolean remoteCameraHidden;
        int screenUpdates;
        int remoteScreenUpdate;
        CallMedia media;
        int candidatesSent;
        boolean localDescriptionSent;
        final LinkedHashSet<String> candidates = new LinkedHashSet<>();
        final List<CallSignal.Candidate> early = new ArrayList<>();
        boolean remoteDescriptionReceived;

        private Call(String id, String peer, boolean video, boolean outgoing, boolean direct) {
            this.id = id;
            this.peer = peer;
            this.video = video;
            this.outgoing = outgoing;
            this.direct = direct;
        }
    }

    private final Context context;
    private final Handler main;
    private final Route route;
    private final CallSignal.Inbox inbox = new CallSignal.Inbox();
    private final Map<String, Long> ended = new LinkedHashMap<>();
    private Call current;
    private final Runnable timeout = () -> {
        if (current == null) return;
        if (current.stage == Stage.RINGING) {
            endCall(current, RingEnd.TIMEOUT, false, "Arama yanıtlanmadı.");
        } else {
            finish(current, "e", "Medya bağlantısı zaman aşımına uğradı.");
        }
    };

    Calls(Context context, Handler main, Route route) {
        this.context = context;
        this.main = main;
        this.route = route;
    }

    Call current() {
        return current;
    }

    boolean negotiating() {
        return current != null && current.stage != Stage.CONNECTED;
    }

    Call dial(String peer, boolean video, boolean direct) {
        if (current != null) return null;
        Call call = new Call(UUID.randomUUID().toString(), peer, video, true, direct);
        route.prepareCapture(call);
        if (!send(call, video ? "v" : "r", video ? "2" : "1")) {
            route.releaseCapture();
            return null;
        }
        current = call;
        setTimeout(RING_MS);
        notifyChange(call, "");
        return call;
    }

    void answer(String id) {
        Call call = matching(id);
        if (call == null || call.outgoing || call.stage != Stage.RINGING) return;
        try {
            route.prepareCapture(call);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not start call service for incoming call", failure);
            finish(call, "f", "Arama hizmeti başlatılamadı. CloseCells açıkken tekrar dene.");
            return;
        }
        if (send(call, "y", call.dualVideo ? "2" : "1")) connect(call);
        else finish(call, "f", directError(call));
    }

    void hangUp(String id) {
        Call call = matching(id);
        if (call == null) return;
        if (!call.outgoing && call.stage == Stage.RINGING) {
            endCall(call, RingEnd.DECLINED, false, "");
        } else {
            finish(call, "e", "");
        }
    }

    void mute(String id) {
        Call call = matching(id);
        if (call == null || call.media == null) return;
        call.muted = !call.muted;
        call.media.mute(call.muted);
        notifyChange(call, "");
    }

    void receive(String peer, String text, long sentAt, boolean direct) throws IOException {
        long now = SystemClock.elapsedRealtime();
        CallSignal.Packet signal = inbox.read(peer + (direct ? ".p2p" : ".https"), text, now);
        if (signal == null) return;
        Call call = matching(signal.id);
        if (call != null && (!call.peer.equals(peer) || call.direct != direct)) return;
        if ("r".equals(signal.type) || "v".equals(signal.type)) {
            if (call == null && sentAt > System.currentTimeMillis() - RING_MS) {
                incoming(peer, signal.id, "v".equals(signal.type), signal.payload, direct, now);
            }
            return;
        }
        if (call == null) {
            if ("e".equals(signal.type) || "f".equals(signal.type)) rememberEnded(peer, signal.id, now);
            return;
        }
        if (signal.type.charAt(0) == 's') {
            if (!call.video || call.stage == Stage.RINGING) return;
            int update = Integer.parseInt(signal.type.substring(1));
            if (update > call.remoteScreenUpdate && ("1".equals(signal.payload) || "0".equals(signal.payload))) {
                call.remoteScreenUpdate = update;
                call.remoteScreenSharing = "1".equals(signal.payload);
                if (!call.remoteScreenSharing) call.remoteCameraHidden = false;
                notifyChange(call, "");
            }
            return;
        }
        switch (signal.type) {
            case "b":
                if (call.outgoing && call.stage == Stage.RINGING) finish(call, null, "Karşı taraf meşgul.");
                break;
            case "e":
                RingEnd ringEnd = RingEnd.read(signal.payload);
                String reason = "Arama sona erdi.";
                if (call.stage == Stage.RINGING && call.outgoing) {
                    reason = ringEnd == RingEnd.DECLINED ? "Karşı taraf aramayı reddetti." : "Arama yanıtlanmadı.";
                }
                endCall(call, ringEnd, true, reason);
                break;
            case "f":
                finish(call, null, "Karşı telefon medya bağlantısını açamadı.");
                break;
            case "y":
                if (call.outgoing && call.stage == Stage.RINGING) {
                    call.dualVideo = CallSignal.dualVideo(call.video, signal.payload);
                    connect(call);
                    if (startMedia(call)) mediaAction(call, () -> call.media.createOffer());
                }
                break;
            case "o":
                if (!call.outgoing && call.stage == Stage.CONNECTING && !call.remoteDescriptionReceived) {
                    call.remoteDescriptionReceived = true;
                    if (startMedia(call)) installDescription(call, signal);
                }
                break;
            case "a":
                if (call.outgoing && call.media != null && !call.remoteDescriptionReceived) {
                    call.remoteDescriptionReceived = true;
                    installDescription(call, signal);
                }
                break;
            default:
                if (call.stage != Stage.RINGING) {
                    CallSignal.Candidate candidate = CallSignal.Candidate.read(signal.payload, call.dualVideo);
                    if (call.direct && candidate.sdp.endsWith(" typ relay")) return;
                    if (call.media != null) mediaAction(call, () -> call.media.addCandidate(candidate));
                    else if (call.early.size() < MAX_CANDIDATES) call.early.add(candidate);
                }
        }
    }

    private void incoming(String peer, String id, boolean video, String capability, boolean direct, long now) {
        ended.values().removeIf(expires -> expires <= now);
        if (ended.containsKey(key(peer, id))) return;
        Call call = new Call(id, peer, video, false, direct);
        call.dualVideo = CallSignal.dualVideo(video, capability);
        if (current != null) {
            send(call, "b", "1");
            rememberEnded(peer, id, now);
            return;
        }
        current = call;
        setTimeout(RING_MS);
        notifyChange(call, "");
    }

    private void connect(Call call) {
        call.stage = Stage.CONNECTING;
        setTimeout(CONNECT_MS);
        notifyChange(call, "");
    }

    private void installDescription(Call call, CallSignal.Packet signal) {
        mediaAction(call, () -> call.media.setRemote(signal.type, signal.payload));
    }

    private boolean startMedia(Call call) {
        call.media = new CallMedia(context, main, call.video, new CallMedia.Listener() {
            @Override public void description(String type, String description) {
                call.localDescriptionSent = send(call, type, description);
                if (!call.localDescriptionSent) {
                    finish(call, "f", "Arama bağlantı bilgisi gönderilemedi.");
                    return;
                }
                for (String candidate : call.candidates) publishCandidate(call, candidate);
            }

            @Override public void candidate(String candidate) {
                if (call.candidates.size() < MAX_CANDIDATES && call.candidates.add(candidate)
                        && call.localDescriptionSent) publishCandidate(call, candidate);
            }

            @Override public void connected(boolean connected) {
                if (connected) {
                    if (call.connectedAt < 0) call.connectedAt = SystemClock.elapsedRealtime();
                    call.stage = Stage.CONNECTED;
                    main.removeCallbacks(timeout);
                } else {
                    if (call.stage != Stage.CONNECTED) return;
                    call.stage = Stage.RECONNECTING;
                    setTimeout(15_000);
                }
                notifyChange(call, "");
            }

            @Override public void routeChanged(CallMediaRoute route) {
                call.mediaRoute = route;
                if (call.connectedAt >= 0) notifyChange(call, "");
            }

            @Override public void controlsChanged(String message) {
                if (current == call) route.controlsChanged(call, message);
            }

            @Override public void screenCaptureStopped() { stopScreenShare(call.id); }

            @Override public void failed(String reason) { finish(call, "f", reason); }
        });
        return mediaAction(call, () -> {
            call.media.start(call.direct ? null : route.turnServer(), call.dualVideo);
            for (CallSignal.Candidate candidate : call.early) call.media.addCandidate(candidate);
            call.early.clear();
            notifyChange(call, "");
        });
    }

    private void publishCandidate(Call call, String candidate) {
        if (send(call, "i" + call.candidatesSent, candidate)) call.candidatesSent++;
    }

    private interface MediaAction { void run() throws IOException; }

    private boolean mediaAction(Call call, MediaAction action) {
        try {
            action.run();
            return true;
        } catch (IOException invalid) {
            Log.w(TAG, "Invalid call connection information", invalid);
            finish(call, "f", "Karşı telefonun arama bağlantı bilgisi işlenemedi.");
            return false;
        } catch (RuntimeException | LinkageError failed) {
            Log.w(TAG, "Call media operation failed", failed);
            finish(call, "f", call.video ? "Aramanın ses ve görüntü kanalları açılamadı."
                    : "Aramanın ses kanalı açılamadı.");
            return false;
        }
    }

    private void notifyChange(Call call, String reason) {
        try {
            route.changed(call, reason);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not present call state", failure);
        }
    }

    private boolean send(Call call, String type, String payload) {
        try {
            return route.signal(call.peer, CallSignal.encode(type, call.id, payload), call.direct);
        } catch (IOException | RuntimeException failure) {
            Log.w(TAG, "Could not queue call signal", failure);
            return false;
        }
    }

    void showVideo(String id, VideoSink local, VideoSink remote, VideoSink display) {
        Call call = matching(id);
        if (call != null && call.media != null) call.media.showVideo(local, remote, display);
    }

    boolean startScreenShare(String id, Intent permission, boolean keepPreview) {
        Call call = matching(id);
        if (call == null || !call.video || call.stage != Stage.CONNECTED || call.media == null
                || call.screenSharing || permission == null) return false;
        try {
            route.screenCapture(true);
            call.media.startScreenShare(permission);
        } catch (RuntimeException | LinkageError failure) {
            Log.w(TAG, "Could not start screen sharing", failure);
            releaseScreenCapture();
            return false;
        }
        call.screenSharing = true;
        call.keepPreviewWhileSharing = keepPreview;
        publishScreenState(call);
        notifyChange(call, "");
        return true;
    }

    void stopScreenShare(String id) {
        Call call = matching(id);
        if (call == null || !call.screenSharing) return;
        try {
            call.media.stopScreenShare();
        } catch (RuntimeException | LinkageError failure) {
            Log.w(TAG, "Could not restore camera after screen sharing", failure);
            route.controlsChanged(call, "Kamera görüntüsü yeniden açılamadı.");
        } finally {
            call.screenSharing = false;
            call.keepPreviewWhileSharing = false;
            releaseScreenCapture();
        }
        publishScreenState(call);
        notifyChange(call, "");
    }

    private void publishScreenState(Call call) {
        sendScreenState(call, ++call.screenUpdates, 3);
    }

    private void sendScreenState(Call call, int update, int attempts) {
        if (current != call || call.screenUpdates != update) return;
        if (!send(call, "s" + update, call.screenSharing ? "1" : "0") && attempts > 1) {
            main.postDelayed(() -> sendScreenState(call, update, attempts - 1), 1000);
        }
    }

    private void releaseScreenCapture() {
        try {
            route.screenCapture(false);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not reset the screen sharing service type", failure);
        }
    }

    private Call matching(String id) {
        return current != null && current.id.equals(id) ? current : null;
    }

    private void setTimeout(long delay) {
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, delay);
    }

    private void rememberEnded(String peer, String id, long now) {
        if (ended.size() >= 128) ended.remove(ended.keySet().iterator().next());
        ended.put(key(peer, id), now + PeerSignal.LIFETIME);
    }

    private static String key(String peer, String id) {
        return peer + "." + id;
    }

    private void finish(Call call, String signal, String reason) {
        finish(call, signal, "1", reason);
    }

    private void endCall(Call call, RingEnd end, boolean remote, String reason) {
        call.missed = end.isMissed(call.stage, call.outgoing, remote);
        finish(call, remote ? null : "e", end.payload, reason);
    }

    private void finish(Call call, String signal, String payload, String reason) {
        if (current != call) return;
        current = null;
        call.stage = Stage.ENDED;
        main.removeCallbacks(timeout);
        rememberEnded(call.peer, call.id, SystemClock.elapsedRealtime());
        if (signal != null) send(call, signal, payload);
        try {
            if (call.media != null) call.media.showVideo(null, null, null);
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not detach call video", failure);
        }
        notifyChange(call, reason);
        try {
            if (call.media != null) call.media.close();
        } catch (RuntimeException | LinkageError failure) {
            Log.w(TAG, "Could not close call media", failure);
        } finally {
            route.releaseCapture();
        }
    }

    private static String directError(Call call) {
        return call.direct ? "Yanıt gönderilemedi. P2P bağlantısını kontrol et."
                : "Yanıt gönderilemedi. İnternet aktarımını kontrol et.";
    }

    void closeRelayCall() {
        if (current != null && !current.direct) close();
    }

    void lostDirectConnection(String peer) {
        if (current != null && current.direct && current.peer.equals(peer)) close();
    }

    void close() {
        if (current != null) finish(current, null, "Arama bağlantısı kapandı.");
    }
}
