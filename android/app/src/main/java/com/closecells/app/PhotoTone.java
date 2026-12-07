package com.closecells.app;

/** Color adjustment shared by the small preview and the exported image. */
final class PhotoTone {
    private final int[] luminanceShift = new int[256];
    private final int saturation;
    private final float redScale;
    private final float blueScale;
    private final float contrast;
    private final int sharpness;

    PhotoTone(MediaEdits.Pixels edit) {
        float amount = edit.strength() / 100f;
        float filterWarmth = switch (edit.tone()) {
            case WARM -> amount;
            case COOL -> -amount;
            default -> 0;
        };
        float temperature = edit.warmth() / 100f + filterWarmth;
        redScale = 1 + temperature * .13f;
        blueScale = 1 - temperature * .13f;
        saturation = Math.round((1 + edit.saturation() / 100f)
                * (edit.tone() == MediaEdits.Tone.MONO ? 1 - amount : 1) * 256);
        contrast = 1 + edit.contrast() / 125f;
        sharpness = edit.sharpen() * 90 / 100;
        for (int i = 0; i < luminanceShift.length; i++) {
            float level = i / 255f;
            luminanceShift[i] = Math.round(edit.brightness() * .8f
                    + edit.shadows() * .85f * (1 - level) * (1 - level)
                    + edit.highlights() * .85f * level * level);
        }
    }

    boolean sharpen() { return sharpness > 0; }

    int color(int pixel, int left, int right, int above, int below) {
        int r = sharpen(16, pixel, left, right, above, below);
        int g = sharpen(8, pixel, left, right, above, below);
        int b = sharpen(0, pixel, left, right, above, below);
        int luma = (54 * r + 183 * g + 19 * b + 128) >> 8;
        int shift = luminanceShift[luma];
        return (pixel & 0xff000000)
                | channel(r, luma, shift, redScale) << 16
                | channel(g, luma, shift, 1) << 8
                | channel(b, luma, shift, blueScale);
    }

    private int sharpen(int shift, int center, int left, int right, int above, int below) {
        int level = (center >> shift) & 255;
        if (sharpness == 0) return level;
        int sum = ((left >> shift) & 255) + ((right >> shift) & 255)
                + ((above >> shift) & 255) + ((below >> shift) & 255);
        return clamp(level + ((4 * level - sum) * sharpness >> 8));
    }

    private int channel(int value, int luma, int shift, float temperature) {
        int colored = luma + ((value - luma) * saturation >> 8);
        return clamp(Math.round(((colored - 128) * contrast + 128 + shift) * temperature));
    }

    private static int clamp(int channel) { return Math.max(0, Math.min(255, channel)); }
}
