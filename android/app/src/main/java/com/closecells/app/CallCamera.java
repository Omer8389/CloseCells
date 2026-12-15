package com.closecells.app;

import android.content.Context;
import android.os.Handler;
import android.util.Log;

import org.webrtc.Camera1Enumerator;
import org.webrtc.Camera2Enumerator;
import org.webrtc.CameraEnumerator;
import org.webrtc.CameraVideoCapturer;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSource;

import java.util.function.Consumer;

final class CallCamera implements AutoCloseable {
    private final Context context;
    private final Handler main;
    private final SurfaceTextureHelper texture;
    private final VideoSource source;
    private final Consumer<String> changed;
    private final Runnable retry = this::resumeIfNeeded;
    private boolean needsReopen;
    private int retries;
    private final CameraEnumerator cameras;
    private final String front;
    private final String back;
    private final CallCameraZoom zoom = new CallCameraZoom();

    private CameraVideoCapturer capturer;
    private String selected;
    private int generation;
    private boolean ready;
    private boolean switching;
    private volatile String opening;

    CallCamera(Context context, Handler main, SurfaceTextureHelper texture, VideoSource source,
               Consumer<String> changed) {
        this.context = context;
        this.main = main;
        this.texture = texture;
        this.source = source;
        this.changed = changed;
        cameras = Camera2Enumerator.isSupported(context)
                ? new Camera2Enumerator(context) : new Camera1Enumerator(true);
        String[] names = cameras.getDeviceNames();
        if (names.length == 0) throw new IllegalStateException("Bu cihazda kamera bulunamadı.");
        String frontName = null;
        String backName = null;
        for (String name : names) {
            if (frontName == null && cameras.isFrontFacing(name)) frontName = name;
            if (backName == null && cameras.isBackFacing(name)) backName = name;
        }
        front = frontName;
        back = backName;
        selected = front != null ? front : back != null ? back : names[0];
    }

    void start() {
        source.setVideoProcessor(zoom);
        openSelected();
    }

    private void openSelected() {
        ready = false;
        opening = null;
        int session = ++generation;
        capturer = cameras.createCapturer(selected, new CameraVideoCapturer.CameraEventsHandler() {
            @Override public void onCameraError(String error) { post(session, CallCamera.this::interrupted); }
            @Override public void onCameraDisconnected() { post(session, CallCamera.this::interrupted); }
            @Override public void onCameraFreezed(String error) { post(session, CallCamera.this::interrupted); }
            @Override public void onCameraOpening(String name) { opening = name; }
            @Override public void onCameraClosed() {}
            @Override public void onFirstFrameAvailable() {
                post(session, () -> {
                    if (ready) return;
                    ready = true;
                    retries = 0;
                    changed.accept("");
                });
            }
        });
        if (capturer == null) throw new IllegalStateException("Kamera açılamadı.");
        capturer.initialize(texture, context, source.getCapturerObserver());
        capturer.startCapture(640, 480, 24);
    }

    boolean isFront() { return selected.equals(front); }
    boolean isBack() { return selected.equals(back); }
    boolean canSwitch() { return front != null && back != null && ready && !switching; }
    boolean canZoom() { return isBack() && ready && !switching; }
    int zoomLevel() { return zoom.level(); }

    void switchCamera() {
        if (!canSwitch()) return;
        String target = isFront() ? back : front;
        int session = generation;
        switching = true;
        zoom.setLevel(CallCameraZoom.MIN);
        try {
            capturer.switchCamera(new CameraVideoCapturer.CameraSwitchHandler() {
                @Override public void onCameraSwitchDone(boolean frontFacing) {
                    post(session, () -> {
                        selected = target;
                        switching = false;
                        changed.accept("");
                    });
                }

                @Override public void onCameraSwitchError(String error) {
                    boolean stoppedPrevious = target.equals(opening);
                    post(session, () -> switchFailed(stoppedPrevious));
                }
            }, target);
            changed.accept("");
        } catch (RuntimeException error) {
            Log.w("CloseCellsCalls", "Could not switch camera", error);
            switchFailed(false);
        }
    }

    private void switchFailed(boolean stoppedPrevious) {
        switching = false;
        if (stoppedPrevious) {
            try {
                // Retain the call's VideoSource and track when reopening the previous lens.
                releaseCapturer();
                openSelected();
            } catch (RuntimeException error) {
                Log.w("CloseCellsCalls", "Could not restore previous camera", error);
                interrupted();
                return;
            }
        }
        changed.accept("Kamera değiştirilemedi.");
    }

    void adjustZoom(int step) {
        if (!canZoom()) return;
        zoom.setLevel(zoom.level() + step);
        changed.accept("");
    }

    private void post(int session, Runnable task) {
        main.post(() -> {
            if (session == generation) task.run();
        });
    }

    // A foreground app can temporarily take the camera. Keep the WebRTC audio and track alive.
    private void interrupted() {
        releaseCapturer();
        needsReopen = true;
        switching = false;
        if (retries == 0) changed.accept("Kamera duraklatıldı. Sesli görüşme devam ediyor.");
        if (retries < 3) main.postDelayed(retry, 1500L << retries++);
    }

    void resumeIfNeeded() {
        if (!needsReopen) return;
        needsReopen = false;
        main.removeCallbacks(retry);
        try {
            openSelected();
        } catch (RuntimeException unavailable) {
            interrupted();
        }
    }

    @Override public void close() {
        needsReopen = false;
        main.removeCallbacks(retry);
        releaseCapturer();
    }

    private void releaseCapturer() {
        ++generation;
        ready = false;
        CameraVideoCapturer active = capturer;
        capturer = null;
        if (active == null) return;
        try {
            active.stopCapture();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } finally {
            active.dispose();
        }
    }
}
