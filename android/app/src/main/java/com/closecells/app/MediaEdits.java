package com.closecells.app;

final class MediaEdits {
    enum Frame {
        ORIGINAL("Orijinal", 0), SQUARE("1:1", 1), PORTRAIT("4:5", .8f), WIDE("16:9", 16f / 9), STORY("9:16", 9f / 16);
        final String label;
        final float aspect;
        Frame(String label, float aspect) {
            this.label = label;
            this.aspect = aspect;
        }
    }

    enum Tone {
        NATURAL("Doğal"), MONO("Siyah beyaz"), WARM("Sıcak"), COOL("Soğuk");
        final String label;
        Tone(String label) { this.label = label; }
    }

    static final int MIN_CLIP_MS = 350;
    int rotation;
    Frame frame = Frame.ORIGINAL;
    Tone tone = Tone.NATURAL;
    int brightness;
    int contrast;
    int saturation;
    int warmth;
    int highlights;
    int shadows;
    int sharpen;
    int vignette;
    int filterStrength = 100;
    int straighten;
    float zoom = 1;
    float panX;
    float panY;
    float speed = 1;
    String caption = "";
    float captionX = CaptionTrack.DEFAULT_X;
    float captionY = CaptionTrack.DEFAULT_Y;
    int captionStartMs;
    int captionEndMs = Integer.MAX_VALUE;
    boolean mute;
    boolean compact;
    int startMs;
    int endMs;

    void reset(int duration) {
        rotation = brightness = contrast = saturation = warmth = highlights = shadows = sharpen = vignette = straighten = startMs = 0;
        zoom = speed = 1;
        panX = panY = 0;
        filterStrength = 100;
        caption = "";
        captionX = CaptionTrack.DEFAULT_X;
        captionY = CaptionTrack.DEFAULT_Y;
        captionStartMs = 0;
        captionEndMs = Integer.MAX_VALUE;
        endMs = duration;
        frame = Frame.ORIGINAL;
        tone = Tone.NATURAL;
        mute = compact = false;
    }

    void trimStart(int value) {
        startMs = Math.max(0, Math.min(value, Math.max(0, endMs - MIN_CLIP_MS)));
    }

    void trimEnd(int value, int duration) {
        endMs = Math.min(duration, Math.max(value, startMs + MIN_CLIP_MS));
    }

    boolean clipped(int duration) {
        return startMs > 0 || endMs < duration;
    }

    record Pixels(Tone tone, int strength, int brightness, int contrast, int saturation,
                  int warmth, int highlights, int shadows, int sharpen) {
        boolean changed() {
            return tone != Tone.NATURAL && strength != 0
                    || brightness != 0 || contrast != 0 || saturation != 0 || warmth != 0
                    || highlights != 0 || shadows != 0 || sharpen != 0;
        }
    }

    Pixels pixels() {
        return new Pixels(tone, filterStrength, brightness, contrast, saturation, warmth, highlights, shadows, sharpen);
    }

    CaptionTrack captionTrack() {
        return new CaptionTrack(caption, captionX, captionY, captionStartMs, captionEndMs);
    }

    void setCaptionRange(CaptionTrack.Range range) {
        captionStartMs = range.startMs();
        captionEndMs = range.endMs();
    }

    record VideoLook(int rotation, Frame frame, Tone tone, int strength, int brightness,
                     int contrast, int saturation, int warmth) { }

    VideoLook videoLook() {
        return new VideoLook(rotation, frame, tone, filterStrength, brightness, contrast, saturation, warmth);
    }

    record Snapshot(int rotation, Frame frame, Pixels pixels, int vignette, int straighten,
                    float zoom, float panX, float panY, float speed, CaptionTrack caption,
                    boolean mute, boolean compact, int startMs, int endMs) { }

    Snapshot snapshot() {
        return new Snapshot(rotation, frame, pixels(), vignette, straighten, zoom, panX, panY, speed,
                captionTrack(), mute, compact, startMs, endMs);
    }

    void restore(Snapshot saved) {
        rotation = saved.rotation;
        frame = saved.frame;
        Pixels pixels = saved.pixels;
        tone = pixels.tone;
        filterStrength = pixels.strength;
        brightness = pixels.brightness;
        contrast = pixels.contrast;
        saturation = pixels.saturation;
        warmth = pixels.warmth;
        highlights = pixels.highlights;
        shadows = pixels.shadows;
        sharpen = pixels.sharpen;
        vignette = saved.vignette;
        straighten = saved.straighten;
        zoom = saved.zoom;
        panX = saved.panX;
        panY = saved.panY;
        speed = saved.speed;
        CaptionTrack text = saved.caption;
        caption = text.text();
        captionX = text.x();
        captionY = text.y();
        captionStartMs = text.startMs();
        captionEndMs = text.endMs();
        mute = saved.mute;
        compact = saved.compact;
        startMs = saved.startMs;
        endMs = saved.endMs;
    }

    static float clamp(float value, float minimum, float maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    static Crop crop(int inputWidth, int inputHeight, int rotation, Frame frame) {
        int width = rotation % 180 == 0 ? inputWidth : inputHeight;
        int height = rotation % 180 == 0 ? inputHeight : inputWidth;
        int cropWidth = width;
        int cropHeight = height;
        if (frame.aspect > 0) {
            if ((float) width / height > frame.aspect) cropWidth = Math.max(1, Math.round(height * frame.aspect));
            else cropHeight = Math.max(1, Math.round(width / frame.aspect));
        }
        return new Crop((width - cropWidth) / 2f, (height - cropHeight) / 2f, cropWidth, cropHeight);
    }

    record Crop(float left, float top, int width, int height) { }
}
