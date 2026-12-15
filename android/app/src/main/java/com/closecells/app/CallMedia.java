package com.closecells.app;

import android.content.Context;
import android.content.Intent;
import android.media.AudioManager;
import android.media.MediaRecorder;
import android.os.Handler;
import android.util.Log;

import org.webrtc.AudioSource;
import org.webrtc.AudioTrack;
import org.webrtc.CandidatePairChangeEvent;
import org.webrtc.DataChannel;
import org.webrtc.DefaultVideoDecoderFactory;
import org.webrtc.DefaultVideoEncoderFactory;
import org.webrtc.EglBase;
import org.webrtc.IceCandidate;
import org.webrtc.MediaConstraints;
import org.webrtc.MediaStream;
import org.webrtc.MediaStreamTrack;
import org.webrtc.PeerConnection;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.RtpSender;
import org.webrtc.RtpTransceiver;
import org.webrtc.SdpObserver;
import org.webrtc.SessionDescription;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSink;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;
import org.webrtc.audio.JavaAudioDeviceModule;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

final class CallMedia implements AutoCloseable {
    interface Listener {
        void description(String type, String description);
        void candidate(String candidate);
        void connected(boolean connected);
        void routeChanged(CallMediaRoute route);
        void controlsChanged(String message);
        void screenCaptureStopped();
        void failed(String reason);
    }

    private final Context context;
    private final Handler main;
    private final Listener listener;
    private final boolean video;
    private final AudioManager audio;
    private final List<CallSignal.Candidate> pending = new ArrayList<>();
    private PeerConnectionFactory factory;
    private PeerConnection connection;
    private AudioSource audioSource;
    private AudioTrack audioTrack;
    private EglBase egl;
    private SurfaceTextureHelper texture;
    private CallCamera camera;
    private VideoSource videoSource;
    private VideoTrack localVideo;
    private VideoTrack remoteVideo;
    private RtpSender videoSender;
    private VideoSource idleSource;
    private VideoTrack idleDisplay;
    private RtpSender screenSender;
    private volatile String remoteScreenMid;
    private VideoTrack remoteDisplay;
    private VideoSink screenSink;
    private CallScreenCapture screenCapture;
    private VideoSink localSink;
    private VideoSink remoteSink;
    private boolean remoteReady;
    private boolean routed;
    private CallAudioOutput audioOutput;
    private int modeBefore;
    private boolean closed;
    private CallMediaRoute mediaRoute = CallMediaRoute.UNKNOWN;

    CallMedia(Context context, Handler main, boolean video, Listener listener) {
        this.context = context;
        this.main = main;
        this.video = video;
        this.listener = listener;
        audio = context.getSystemService(AudioManager.class);
    }

    void start(PeerConnection.IceServer turn, boolean dualVideo) {
        PeerTransport.initialize(context);
        if (video) egl = EglBase.create();
        JavaAudioDeviceModule audioDevice = JavaAudioDeviceModule.builder(context)
                .setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
                .setAudioAttributes(CallAudioOutput.voiceAttributes())
                .setAudioRecordErrorCallback(new JavaAudioDeviceModule.AudioRecordErrorCallback() {
                    @Override public void onWebRtcAudioRecordInitError(String error) { microphoneFailed(); }
                    @Override public void onWebRtcAudioRecordStartError(
                            JavaAudioDeviceModule.AudioRecordStartErrorCode code, String error) { microphoneFailed(); }
                    @Override public void onWebRtcAudioRecordError(String error) { microphoneFailed(); }
                }).createAudioDeviceModule();
        try {
            PeerConnectionFactory.Builder builder = PeerConnectionFactory.builder().setAudioDeviceModule(audioDevice);
            if (video) builder.setVideoEncoderFactory(new DefaultVideoEncoderFactory(egl.getEglBaseContext(), false, false))
                    .setVideoDecoderFactory(new DefaultVideoDecoderFactory(egl.getEglBaseContext()));
            factory = builder.createPeerConnectionFactory();
        } finally {
            audioDevice.release();
        }
        List<PeerConnection.IceServer> servers = new ArrayList<>(Arrays.asList(
                PeerConnection.IceServer.builder("stun:stun.cloudflare.com:3478").createIceServer(),
                PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer()));
        if (turn != null) servers.add(turn);
        PeerConnection.RTCConfiguration config = new PeerConnection.RTCConfiguration(servers);
        config.sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN;
        config.bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE;
        config.rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE;
        connection = factory.createPeerConnection(config, new Events());
        if (connection == null) throw new IllegalStateException("WebRTC oturumu oluşturulamadı.");

        modeBefore = audio.getMode();
        audioOutput = new CallAudioOutput(audio, listener::controlsChanged);
        audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
        routed = true;
        audioOutput.start(context, video);

        audioSource = factory.createAudioSource(new MediaConstraints());
        audioTrack = factory.createAudioTrack("closecells-audio", audioSource);
        if (connection.addTrack(audioTrack, Collections.singletonList("closecells-call")) == null) {
            throw new IllegalStateException("Ses kanalı açılamadı.");
        }
        if (video) startCamera();
        if (video && dualVideo) {
            // Reserve the second video section before offer/answer. No projection or
            // display frames exist until the user grants MediaProjection permission.
            idleSource = factory.createVideoSource(true);
            idleDisplay = factory.createVideoTrack("closecells-screen", idleSource);
            screenSender = connection.addTrack(idleDisplay, Collections.singletonList("closecells-display"));
            if (screenSender == null) throw new IllegalStateException("Ekran kanalı açılamadı.");
        }
    }

    private void microphoneFailed() {
        dispatch(() -> listener.failed("Mikrofon açılamadı."));
    }

    private void startCamera() {
        texture = SurfaceTextureHelper.create("CloseCellsCamera", egl.getEglBaseContext());
        if (texture == null) throw new IllegalStateException("Kamera görüntüsü başlatılamadı.");
        videoSource = factory.createVideoSource(false);
        camera = new CallCamera(context, main, texture, videoSource, listener::controlsChanged);
        localVideo = factory.createVideoTrack("closecells-video", videoSource);
        videoSender = connection.addTrack(localVideo, Collections.singletonList("closecells-call"));
        if (videoSender == null) {
            throw new IllegalStateException("Görüntü kanalı açılamadı.");
        }
        camera.start();
    }

    CallCamera camera() { return camera; }

    CallAudioOutput audioOutput() { return audioOutput; }

    void startScreenShare(Intent permission) {
        if (closed || videoSender == null || screenCapture != null) throw new IllegalStateException();
        CallScreenCapture capture = new CallScreenCapture(context, main, factory, egl.getEglBaseContext(),
                listener::screenCaptureStopped);
        try {
            RtpSender target = screenSender != null ? screenSender : videoSender;
            if (!target.setTrack(capture.start(permission), false)) {
                throw new IllegalStateException("Screen track could not be selected");
            }
            screenCapture = capture;
        } catch (RuntimeException | LinkageError error) {
            capture.close();
            throw error;
        }
    }

    void pauseDisplay(boolean paused) {
        if (screenCapture != null) screenCapture.pause(paused);
    }

    void stopScreenShare() {
        CallScreenCapture capture = screenCapture;
        if (capture == null) return;
        screenCapture = null;
        try {
            RtpSender target = screenSender != null ? screenSender : videoSender;
            if (!target.setTrack(screenSender != null ? idleDisplay : localVideo, false)) {
                throw new IllegalStateException("Video track could not be restored");
            }
        } finally {
            capture.close();
        }
    }

    void createOffer() {
        connection.createOffer(createDescription("o"), new MediaConstraints());
    }

    void setRemote(String type, String description) throws IOException {
        SessionDescription.Type sdpType = "o".equals(type)
                ? SessionDescription.Type.OFFER : SessionDescription.Type.ANSWER;
        String clean = CallSignal.description(description, video, screenSender != null);
        if (screenSender != null) remoteScreenMid = CallSignal.screenMid(clean);
        connection.setRemoteDescription(new DescriptionEvents() {
            @Override public void onSetSuccess() {
                dispatch(() -> {
                    remoteReady = true;
                    for (CallSignal.Candidate candidate : pending) install(candidate);
                    pending.clear();
                    if (sdpType == SessionDescription.Type.OFFER) {
                        connection.createAnswer(createDescription("a"), new MediaConstraints());
                    }
                });
            }
        }, new SessionDescription(sdpType, clean));
    }

    private SdpObserver createDescription(String type) {
        return new DescriptionEvents() {
            @Override public void onCreateSuccess(SessionDescription description) {
                dispatch(() -> connection.setLocalDescription(new DescriptionEvents() {
                    @Override public void onSetSuccess() {
                        dispatch(() -> {
                            try {
                                listener.description(type, CallSignal.description(description.description, video,
                                        screenSender != null));
                            } catch (IOException invalid) {
                                listener.failed("Arama bağlantı bilgisi oluşturulamadı.");
                            }
                        });
                    }
                }, description));
            }
        };
    }

    void addCandidate(CallSignal.Candidate candidate) {
        if (remoteReady) install(candidate);
        else if (pending.size() < 24) pending.add(candidate);
    }

    private void install(CallSignal.Candidate candidate) {
        connection.addIceCandidate(new IceCandidate(candidate.mid, candidate.line, candidate.sdp));
    }

    EglBase.Context eglContext() {
        return egl == null ? null : egl.getEglBaseContext();
    }

    void showVideo(VideoSink local, VideoSink remote, VideoSink display) {
        if (localVideo != null && localSink != null && localSink != local) localVideo.removeSink(localSink);
        if (remoteVideo != null && remoteSink != null && remoteSink != remote) remoteVideo.removeSink(remoteSink);
        if (remoteDisplay != null && screenSink != null && screenSink != display) remoteDisplay.removeSink(screenSink);
        if (localVideo != null && local != null && localSink != local) localVideo.addSink(local);
        if (remoteVideo != null && remote != null && remoteSink != remote) remoteVideo.addSink(remote);
        if (remoteDisplay != null && display != null && screenSink != display) remoteDisplay.addSink(display);
        localSink = local;
        remoteSink = remote;
        screenSink = display;
    }

    void mute(boolean muted) {
        if (audioTrack != null) audioTrack.setEnabled(!muted);
    }

    private void updateRoute(CallMediaRoute route) {
        if (route == CallMediaRoute.UNKNOWN || mediaRoute == route) return;
        mediaRoute = route;
        listener.routeChanged(route);
    }

    private void readSelectedRoute() {
        if (mediaRoute != CallMediaRoute.UNKNOWN) return;
        try {
            connection.getStats(report -> {
                CallMediaRoute route = CallMediaRoute.fromStats(report.getStatsMap());
                dispatch(() -> {
                    if (mediaRoute == CallMediaRoute.UNKNOWN) updateRoute(route);
                });
            });
        } catch (RuntimeException failure) {
            Log.w("CloseCellsCalls", "Could not read selected media route", failure);
        }
    }

    private void dispatch(Runnable task) {
        main.post(() -> {
            if (closed) return;
            try {
                task.run();
            } catch (RuntimeException error) {
                listener.failed("Medya bağlantısı kesildi.");
            }
        });
    }

    @Override public void close() {
        closed = true;
        try {
            stopScreenShare();
        } catch (RuntimeException | LinkageError failure) {
            Log.w("CloseCellsCalls", "Could not restore the video sender while ending the call", failure);
        }
        try {
            showVideo(null, null, null);
            if (connection != null) connection.dispose();
            if (audioTrack != null) audioTrack.dispose();
            if (audioSource != null) audioSource.dispose();
            if (camera != null) camera.close();
            if (localVideo != null) localVideo.dispose();
            if (videoSource != null) videoSource.dispose();
            if (idleDisplay != null) idleDisplay.dispose();
            if (idleSource != null) idleSource.dispose();
            if (texture != null) texture.dispose();
            if (factory != null) factory.dispose();
            if (egl != null) egl.release();
        } finally {
            try {
                if (routed && audioOutput != null) audioOutput.close();
            } finally {
                if (routed) audio.setMode(modeBefore);
            }
        }
    }

    private class DescriptionEvents implements SdpObserver {
        @Override public void onCreateSuccess(SessionDescription description) {}
        @Override public void onSetSuccess() {}
        @Override public void onCreateFailure(String error) {
            dispatch(() -> listener.failed("Arama bağlantısı oluşturulamadı."));
        }
        @Override public void onSetFailure(String error) {
            dispatch(() -> listener.failed("Karşı telefonun bağlantı bilgisi kabul edilmedi."));
        }
    }

    private final class Events implements PeerConnection.Observer {
        @Override public void onIceCandidate(IceCandidate candidate) {
            String sdp = PeerSignal.callCandidate(candidate.sdp);
            if (sdp != null && PeerSignal.validMid(candidate.sdpMid)
                    && candidate.sdpMLineIndex >= 0 && candidate.sdpMLineIndex <= (screenSender == null ? 1 : 2)) {
                dispatch(() -> listener.candidate(candidate.sdpMid + "\n" + candidate.sdpMLineIndex + "\n" + sdp));
            }
        }

        @Override public void onSelectedCandidatePairChanged(CandidatePairChangeEvent event) {
            CallMediaRoute route = CallMediaRoute.fromCandidates(
                    event.local == null ? null : event.local.sdp, event.remote == null ? null : event.remote.sdp);
            dispatch(() -> updateRoute(route));
        }

        @Override public void onConnectionChange(PeerConnection.PeerConnectionState state) {
            dispatch(() -> {
                if (state == PeerConnection.PeerConnectionState.CONNECTED) {
                    listener.connected(true);
                    readSelectedRoute();
                } else if (state == PeerConnection.PeerConnectionState.DISCONNECTED) listener.connected(false);
                else if (state == PeerConnection.PeerConnectionState.FAILED) {
                    listener.failed("Medya yolu bulunamadı. Farklı ağlarda TURN gerekebilir.");
                }
            });
        }

        @Override public void onTrack(RtpTransceiver transceiver) {
            MediaStreamTrack track = transceiver.getReceiver().track();
            if (track instanceof VideoTrack) {
                // Track callbacks may arrive in either order. The negotiated MID is stable across replaceTrack.
                String mid = transceiver.getMid();
                boolean display = remoteScreenMid != null && (remoteScreenMid.equals(mid)
                        || (mid == null && "closecells-screen".equals(track.id())));
                dispatch(() -> {
                    if (display) {
                        if (remoteDisplay != null && screenSink != null) remoteDisplay.removeSink(screenSink);
                        remoteDisplay = (VideoTrack) track;
                        if (screenSink != null) remoteDisplay.addSink(screenSink);
                        return;
                    }
                    if (remoteVideo != null && remoteSink != null) remoteVideo.removeSink(remoteSink);
                    remoteVideo = (VideoTrack) track;
                    if (remoteSink != null) remoteVideo.addSink(remoteSink);
                });
            }
        }

        @Override public void onSignalingChange(PeerConnection.SignalingState state) {}
        @Override public void onIceConnectionChange(PeerConnection.IceConnectionState state) {}
        @Override public void onIceConnectionReceivingChange(boolean receiving) {}
        @Override public void onIceGatheringChange(PeerConnection.IceGatheringState state) {}
        @Override public void onIceCandidatesRemoved(IceCandidate[] candidates) {}
        @Override public void onAddStream(MediaStream stream) {}
        @Override public void onRemoveStream(MediaStream stream) {}
        @Override public void onDataChannel(DataChannel channel) { main.post(channel::dispose); }
        @Override public void onRenegotiationNeeded() {}
    }
}
