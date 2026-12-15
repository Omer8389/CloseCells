package com.closecells.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.media.projection.MediaProjection;
import android.os.Build;
import android.os.Handler;
import android.util.Log;
import android.view.Display;

import org.webrtc.EglBase;
import org.webrtc.CapturerObserver;
import org.webrtc.VideoFrame;
import org.webrtc.PeerConnectionFactory;
import org.webrtc.ScreenCapturerAndroid;
import org.webrtc.SurfaceTextureHelper;
import org.webrtc.VideoSource;
import org.webrtc.VideoTrack;

final class CallScreenCapture implements AutoCloseable {
    private static final String TAG = "CloseCellsCalls";
    private static final int FPS = 15;
    private static final int MAX_EDGE = 1600;
    private final Context context;
    private final Handler main;
    private final PeerConnectionFactory factory;
    private final EglBase.Context egl;
    private final Runnable stopped;
    private final DisplayManager displays;
    private final DisplayManager.DisplayListener displayListener = new DisplayManager.DisplayListener() {
        @Override public void onDisplayAdded(int id) {}
        @Override public void onDisplayRemoved(int id) {}
        @Override public void onDisplayChanged(int id) {
            if (id != Display.DEFAULT_DISPLAY || closed) return;
            Point size = displaySize();
            resize(size.x, size.y);
        }
    };
    private ScreenCapturerAndroid capturer;
    private SurfaceTextureHelper texture;
    private VideoSource source;
    private VideoTrack track;
    private boolean initialized;
    private boolean watchingDisplay;
    private boolean closed;
    private volatile boolean paused;
    private Point size;

    CallScreenCapture(Context context, Handler main, PeerConnectionFactory factory,
                      EglBase.Context egl, Runnable stopped) {
        this.context = context;
        this.main = main;
        this.factory = factory;
        this.egl = egl;
        this.stopped = stopped;
        displays = context.getSystemService(DisplayManager.class);
    }

    VideoTrack start(Intent permission) {
        texture = SurfaceTextureHelper.create("CloseCellsScreen", egl);
        if (texture == null) throw new IllegalStateException("Screen texture could not be created");
        source = factory.createVideoSource(true);
        track = factory.createVideoTrack("closecells-screen", source);
        capturer = new ScreenCapturerAndroid(permission, new MediaProjection.Callback() {
            @Override public void onStop() {
                main.post(() -> { if (!closed) stopped.run(); });
            }

            @Override public void onCapturedContentResize(int width, int height) {
                main.post(() -> resize(width, height));
            }
        });
        CapturerObserver output = source.getCapturerObserver();
        capturer.initialize(texture, context, new CapturerObserver() {
            @Override public void onCapturerStarted(boolean ok) { output.onCapturerStarted(ok); }
            @Override public void onCapturerStopped() { output.onCapturerStopped(); }
            @Override public void onFrameCaptured(VideoFrame frame) {
                if (!paused) output.onFrameCaptured(frame);
            }
        });
        initialized = true;
        Point display = displaySize();
        size = captureSize(display.x, display.y);
        source.adaptOutputFormat(size.x, size.y, FPS);
        capturer.startCapture(size.x, size.y, FPS);
        if (capturer.getMediaProjection() == null) throw new IllegalStateException("No media projection");
        if (Build.VERSION.SDK_INT < 34 && displays != null) {
            displays.registerDisplayListener(displayListener, main);
            watchingDisplay = true;
        }
        return track;
    }

    // Never forward a projection of the call itself (including its protected video surfaces).
    void pause(boolean paused) { this.paused = paused; }

    private Point displaySize() {
        Display display = displays == null ? null : displays.getDisplay(Display.DEFAULT_DISPLAY);
        if (display == null) return new Point(context.getResources().getDisplayMetrics().widthPixels,
                context.getResources().getDisplayMetrics().heightPixels);
        Point resolution = new Point();
        display.getRealSize(resolution);
        return resolution;
    }

    private static Point captureSize(int width, int height) {
        float scale = Math.min(1f, MAX_EDGE / (float) Math.max(1, Math.max(width, height)));
        return new Point(Math.max(2, Math.round(width * scale) & ~1),
                Math.max(2, Math.round(height * scale) & ~1));
    }

    private void resize(int width, int height) {
        if (closed || width <= 0 || height <= 0) return;
        Point next = captureSize(width, height);
        if (next.equals(size)) return;
        try {
            source.adaptOutputFormat(next.x, next.y, FPS);
            capturer.changeCaptureFormat(next.x, next.y, FPS);
            size = next;
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not resize the shared screen", failure);
            stopped.run();
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (watchingDisplay) release(() -> displays.unregisterDisplayListener(displayListener));
        if (initialized) {
            release(capturer::stopCapture);
            MediaProjection projection = capturer.getMediaProjection();
            if (projection != null) release(projection::stop);
        }
        if (capturer != null) release(capturer::dispose);
        if (track != null) release(track::dispose);
        if (source != null) release(source::dispose);
        if (texture != null) release(texture::dispose);
    }

    private static void release(Runnable operation) {
        try {
            operation.run();
        } catch (RuntimeException | LinkageError failure) {
            Log.w(TAG, "Could not release a screen capture resource", failure);
        }
    }
}
