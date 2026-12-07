package com.closecells.app;

import org.junit.Test;

import static org.junit.Assert.*;

public final class CaptionTrackTest {
    @Test public void previewOnlyShowsTextBetweenItsHandles() {
        CaptionTrack text = new CaptionTrack("Merhaba", .7f, .3f, 1750, 2600);
        assertFalse(text.visibleAt(1749));
        assertTrue(text.visibleAt(1750));
        assertTrue(text.visibleAt(2599));
        assertFalse(text.visibleAt(2600));
    }

    @Test public void videoExportUsesTimeRelativeToTheCut() {
        CaptionTrack text = new CaptionTrack("Merhaba", .7f, .3f, 1750, 6200);
        CaptionTrack.Range interval = text.exportRange(3000, 7500);
        assertEquals(new CaptionTrack.Range(0, 3200), interval);
        assertTrue(interval.containsUs(3199999));
        assertFalse(interval.containsUs(3200000));
        assertEquals(new CaptionTrack.Range(750, 3000), text.exportRange(1000, 4000));
    }

    @Test public void textOutsideTheCutIsInvisibleButCanBeMovedBackIn() {
        CaptionTrack text = new CaptionTrack("Merhaba", .7f, .3f, 1750, 2600);
        assertTrue(text.exportRange(4000, 7000).empty());
        assertEquals(new CaptionTrack.Range(4000, 7000), text.editorRange(4000, 7000));
    }

    @Test public void timingHandlesStayInsideTheCutAndDoNotCross() {
        CaptionTrack.Range selected = new CaptionTrack.Range(2000, 3600);
        assertEquals(new CaptionTrack.Range(3520, 3600), CaptionTrack.changeStart(selected, 5000, 1200));
        assertEquals(new CaptionTrack.Range(2000, 2080), CaptionTrack.changeEnd(selected, 1000, 5500));
        assertEquals(new CaptionTrack.Range(1200, 3600), CaptionTrack.changeStart(selected, 0, 1200));
        assertEquals(new CaptionTrack.Range(2000, 5500), CaptionTrack.changeEnd(selected, 9000, 5500));
    }

    @Test public void theWholeLabelStaysInsideThePicture() {
        assertEquals(.15f, CaptionTrack.center(-.01f, 400, 120), .0001f);
        assertEquals(.85f, CaptionTrack.center(.98f, 400, 120), .0001f);
        assertEquals(.68f, CaptionTrack.center(.68f, 400, 120), .0001f);
    }

    @Test public void undoRestoresCaptionPositionAndTimingWithoutChangingTheOriginal() {
        MediaEdits draft = new MediaEdits();
        MediaEdits original = new MediaEdits();
        draft.reset(5000);
        original.reset(5000);
        draft.caption = "Başlık";
        draft.captionX = .28f;
        draft.captionY = .57f;
        draft.setCaptionRange(new CaptionTrack.Range(900, 2300));
        MediaEdits.Snapshot placed = draft.snapshot();
        draft.reset(5000);
        draft.restore(placed);
        assertEquals(new CaptionTrack("Başlık", .28f, .57f, 900, 2300), draft.captionTrack());
        assertTrue(original.caption.isEmpty());
    }
}
