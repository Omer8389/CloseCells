package com.closecells.app;

import org.junit.Test;

import static org.junit.Assert.*;

public final class PhotoToneTest {
    @Test public void identityPreservesColorAndAlpha() {
        MediaEdits edits = new MediaEdits();
        assertFalse(edits.pixels().changed());
        assertEquals(0x6FCB426A, color(edits, 0x6FCB426A));
    }

    @Test public void blackAndWhiteIntensityBlendsWithOriginalColor() {
        MediaEdits edits = new MediaEdits();
        edits.tone = MediaEdits.Tone.MONO;
        edits.filterStrength = 0;
        assertEquals(0xFFFF0000, color(edits, 0xFFFF0000));
        edits.filterStrength = 50;
        int blended = color(edits, 0xFFFF0000);
        edits.filterStrength = 100;
        int gray = color(edits, 0xFFFF0000);
        assertEquals(red(gray), gray & 255);
        assertTrue(red(blended) > red(gray));
        assertTrue(red(blended) < 255);
    }

    @Test public void tonalControlsTargetDifferentBrightnessRanges() {
        MediaEdits edits = new MediaEdits();
        edits.shadows = 60;
        int shadowLift = red(color(edits, 0xFF303030)) - 0x30;
        int lightLift = red(color(edits, 0xFFC0C0C0)) - 0xC0;
        assertTrue(shadowLift > lightLift);
        edits.shadows = 0;
        edits.highlights = -60;
        int lightReduction = 0xC0 - red(color(edits, 0xFFC0C0C0));
        int shadeReduction = 0x30 - red(color(edits, 0xFF303030));
        assertTrue(lightReduction > shadeReduction);
    }

    @Test public void sharpeningIncreasesACenterPixelsContrast() {
        MediaEdits edits = new MediaEdits();
        edits.sharpen = 65;
        PhotoTone tone = new PhotoTone(edits.pixels());
        int dark = 0xFF424242;
        int light = 0xFF909090;
        assertTrue(red(tone.color(light, dark, dark, dark, dark)) > red(light));
        assertEquals(light, tone.color(light, light, light, light, light));
    }

    @Test public void anEditSnapshotRestoresGeometrySpeedCaptionAndTone() {
        MediaEdits edits = new MediaEdits();
        edits.reset(10000);
        edits.frame = MediaEdits.Frame.STORY;
        edits.straighten = -8;
        edits.zoom = 1.4f;
        edits.panY = .4f;
        edits.tone = MediaEdits.Tone.WARM;
        edits.filterStrength = 64;
        edits.speed = .5f;
        edits.caption = "Gün batımı";
        edits.trimStart(2100);
        edits.trimEnd(8600, 10000);
        MediaEdits.Snapshot previous = edits.snapshot();
        edits.reset(10000);
        assertNotEquals(previous, edits.snapshot());
        edits.restore(previous);
        assertEquals(previous, edits.snapshot());
    }

    private static int red(int pixel) { return (pixel >> 16) & 255; }

    private static int color(MediaEdits edits, int value) {
        return new PhotoTone(edits.pixels()).color(value, value, value, value, value);
    }
}
