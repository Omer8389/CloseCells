package com.closecells.app;

import org.junit.Test;

import static org.junit.Assert.*;

public final class MediaEditsTest {
    @Test public void cropsInTheOrientationTheUserSees() {
        MediaEdits.Crop square = MediaEdits.crop(4000, 3000, 90, MediaEdits.Frame.SQUARE);
        assertEquals(new MediaEdits.Crop(0, 500, 3000, 3000), square);
        MediaEdits.Crop wide = MediaEdits.crop(4000, 3000, 90, MediaEdits.Frame.WIDE);
        assertEquals(new MediaEdits.Crop(0, 1156, 3000, 1688), wide);
    }

    @Test public void keepsTheEntireImageWhenTheFrameIsOriginal() {
        assertEquals(new MediaEdits.Crop(0, 0, 3000, 4000),
                MediaEdits.crop(4000, 3000, 270, MediaEdits.Frame.ORIGINAL));
        assertEquals(new MediaEdits.Crop(0, 0, 1000, 800),
                MediaEdits.crop(1000, 800, 180, MediaEdits.Frame.ORIGINAL));
    }

    @Test public void trimBoundsNeverCross() {
        MediaEdits edits = new MediaEdits();
        edits.reset(10000);
        edits.trimStart(12000);
        assertEquals(10000 - MediaEdits.MIN_CLIP_MS, edits.startMs);
        edits.trimStart(3000);
        edits.trimEnd(2000, 10000);
        assertEquals(3000 + MediaEdits.MIN_CLIP_MS, edits.endMs);
        assertTrue(edits.clipped(10000));
    }

    @Test public void aClipShorterThanTheMinimumRemainsUsable() {
        MediaEdits edits = new MediaEdits();
        edits.reset(200);
        edits.trimStart(150);
        edits.trimEnd(100, 200);
        assertEquals(0, edits.startMs);
        assertEquals(200, edits.endMs);
        assertFalse(edits.clipped(200));
    }

    @Test public void resetClearsAllEditsAndRestoresFullDuration() {
        MediaEdits edits = new MediaEdits();
        edits.rotation = 270;
        edits.frame = MediaEdits.Frame.PORTRAIT;
        edits.tone = MediaEdits.Tone.MONO;
        edits.brightness = 10;
        edits.contrast = -40;
        edits.saturation = 40;
        edits.mute = true;
        edits.compact = true;
        edits.endMs = 50;
        edits.reset(1250);
        assertEquals(MediaEdits.Frame.ORIGINAL, edits.frame);
        assertEquals(MediaEdits.Tone.NATURAL, edits.tone);
        assertEquals(0, edits.rotation);
        assertEquals(0, edits.brightness);
        assertEquals(0, edits.contrast);
        assertEquals(0, edits.saturation);
        assertFalse(edits.mute);
        assertFalse(edits.compact);
        assertFalse(edits.clipped(1250));
    }
}
