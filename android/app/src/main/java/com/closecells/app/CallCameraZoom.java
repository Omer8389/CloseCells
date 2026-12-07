package com.closecells.app;

import org.webrtc.VideoFrame;
import org.webrtc.VideoProcessor;
import org.webrtc.VideoSink;

final class CallCameraZoom implements VideoProcessor {
    // Each step is half a unit of magnification.
    static final int MIN = 2;
    static final int MAX = 8;

    private volatile int level = MIN;
    private VideoSink sink;

    int level() { return level; }

    void setLevel(int level) { this.level = Math.max(MIN, Math.min(MAX, level)); }

    @Override public void setSink(VideoSink sink) { this.sink = sink; }
    @Override public void onCapturerStarted(boolean success) {}
    @Override public void onCapturerStopped() {}

    @Override public void onFrameCaptured(VideoFrame frame) {
        VideoSink output = sink;
        if (output == null) return;
        int zoom = level;
        if (zoom == MIN) {
            output.onFrame(frame);
            return;
        }

        VideoFrame.Buffer input = frame.getBuffer();
        int width = input.getWidth();
        int height = input.getHeight();
        int cropWidth = cropSize(width, zoom);
        int cropHeight = cropSize(height, zoom);
        // Keep the crop origin aligned for I420 buffers as well as camera textures.
        int x = ((width - cropWidth) / 2) & ~1;
        int y = ((height - cropHeight) / 2) & ~1;
        VideoFrame.Buffer cropped = input.cropAndScale(x, y, cropWidth, cropHeight, width, height);
        VideoFrame result = new VideoFrame(cropped, frame.getRotation(), frame.getTimestampNs());
        try {
            output.onFrame(result);
        } finally {
            result.release();
        }
    }

    private static int cropSize(int size, int zoom) {
        return size < 2 ? size : Math.max(2, (int) (size * 2L / zoom) & ~1);
    }
}
