package com.closecells.app;

import org.junit.Test;
import org.webrtc.VideoFrame;
import org.webrtc.VideoProcessor;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

public final class CallCameraZoomTest {
    @Test public void zoomCropsTheFrameSentToWebRtcAndPreservesRotationAndTime() {
        CallCameraZoom zoom = new CallCameraZoom();
        Buffer input = new Buffer(640, 480);
        List<VideoFrame> output = new ArrayList<>();
        zoom.setSink(output::add);
        zoom.setLevel(4);

        zoom.onFrameCaptured(new VideoFrame(input, 90, 1234));

        assertArrayEquals(new int[]{160, 120, 320, 240, 640, 480}, input.crop);
        assertEquals(1, output.size());
        assertEquals(90, output.get(0).getRotation());
        assertEquals(1234L, output.get(0).getTimestampNs());
        assertEquals(640, output.get(0).getBuffer().getWidth());
        assertEquals(480, output.get(0).getBuffer().getHeight());
        assertEquals(1, input.cropped.releases);
        assertEquals(0, input.releases);
    }

    @Test public void zoomIsBoundedAndOneXForwardsTheOriginalFrame() {
        CallCameraZoom zoom = new CallCameraZoom();
        Buffer input = new Buffer(640, 480);
        VideoFrame frame = new VideoFrame(input, 0, 1234);
        List<VideoFrame> output = new ArrayList<>();
        zoom.setSink(output::add);

        zoom.setLevel(1);
        assertEquals(CallCameraZoom.MIN, zoom.level());
        zoom.onFrameCaptured(frame);
        assertSame(frame, output.get(0));
        assertNull(input.crop);

        zoom.setLevel(11);
        assertEquals(CallCameraZoom.MAX, zoom.level());
        zoom.onFrameCaptured(frame);
        assertArrayEquals(new int[]{240, 180, 160, 120, 640, 480}, input.crop);
    }

    @Test public void honoursWebRtcAdaptationAndFrameDropsBeforeApplyingZoom() {
        CallCameraZoom zoom = new CallCameraZoom();
        zoom.setLevel(3);
        Buffer input = new Buffer(640, 480);
        VideoFrame frame = new VideoFrame(input, 270, 1234);
        List<VideoFrame> output = new ArrayList<>();
        zoom.setSink(output::add);
        zoom.onFrameCaptured(frame, new VideoProcessor.FrameAdaptationParameters(0, 0, 640, 480, 320, 240, 2000, true));
        assertNull(input.crop);
        assertEquals(0, output.size());

        zoom.onFrameCaptured(frame, new VideoProcessor.FrameAdaptationParameters(0, 0, 640, 480, 320, 240, 3000, false));
        assertArrayEquals(new int[]{0, 0, 640, 480, 320, 240}, input.crop);
        assertArrayEquals(new int[]{54, 40, 212, 160, 320, 240}, input.cropped.crop);
        assertEquals(3000L, output.get(0).getTimestampNs());
        assertEquals(270, output.get(0).getRotation());
        assertEquals(1, input.cropped.releases);
    }

    private static final class Buffer implements VideoFrame.Buffer {
        private final int width;
        private final int height;
        private int[] crop;
        private Buffer cropped;
        private int releases;

        Buffer(int width, int height) {
            this.width = width;
            this.height = height;
        }

        @Override public int getWidth() { return width; }
        @Override public int getHeight() { return height; }
        @Override public VideoFrame.I420Buffer toI420() { throw new UnsupportedOperationException(); }
        @Override public void retain() {}
        @Override public void release() { releases++; }
        @Override public VideoFrame.Buffer cropAndScale(int x, int y, int cropWidth, int cropHeight,
                                                        int scaledWidth, int scaledHeight) {
            crop = new int[]{x, y, cropWidth, cropHeight, scaledWidth, scaledHeight};
            cropped = new Buffer(scaledWidth, scaledHeight);
            return cropped;
        }
    }
}
