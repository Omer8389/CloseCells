package com.closecells.app;

import android.content.Context;
import android.graphics.SurfaceTexture;
import android.view.TextureView;

import org.webrtc.EglBase;
import org.webrtc.EglRenderer;
import org.webrtc.GlRectDrawer;
import org.webrtc.ThreadUtils;
import org.webrtc.VideoFrame;
import org.webrtc.VideoSink;

import java.util.concurrent.CountDownLatch;

// A TextureView is composited inside the preview's rounded outline. The call window is secure.
final class VideoPreview extends TextureView implements TextureView.SurfaceTextureListener, VideoSink {
    private final EglRenderer renderer = new EglRenderer("CloseCellsPreview");
    private boolean released;

    VideoPreview(Context context) {
        super(context);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void init(EglBase.Context context) {
        renderer.init(context, EglBase.CONFIG_PLAIN, new GlRectDrawer());
        setSurfaceTextureListener(this);
        if (isAvailable()) onSurfaceTextureAvailable(getSurfaceTexture(), getWidth(), getHeight());
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        if (released) return;
        onSurfaceTextureSizeChanged(texture, width, height);
        renderer.createEglSurface(texture);
    }

    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
        if (!released && width > 0 && height > 0) renderer.setLayoutAspectRatio((float) width / height);
    }

    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        if (!released) {
            CountDownLatch detached = new CountDownLatch(1);
            renderer.releaseEglSurface(detached::countDown);
            ThreadUtils.awaitUninterruptibly(detached);
        }
        return true;
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {}

    @Override public void onFrame(VideoFrame frame) { renderer.onFrame(frame); }
    void clearImage() { renderer.clearImage(); }
    void setMirror(boolean mirror) { renderer.setMirror(mirror); }

    void release() {
        if (released) return;
        released = true;
        renderer.release();
    }
}
