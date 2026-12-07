package com.closecells.app;

import org.junit.Test;

import static org.junit.Assert.*;

public final class DocumentCornersTest {
    private static final int WIDTH = 144;
    private static final int HEIGHT = 192;
    private static final int[] PAGE = {31, 25, 115, 33, 127, 167, 20, 175};

    @Test public void findsAllFourCornersOfAnAngledPrintedPage() {
        DocumentCorners.Quad found = detect(PAGE, 195, 67, true);
        assertNotNull(found);
        assertCorners(found, PAGE);
        assertEquals(1 - found.y(0), found.x(0, 90), .001);
        assertEquals(found.x(0), found.y(0, 90), .001);
    }

    @Test public void findsDarkerPageAgainstLightSurface() {
        assertCorners(detect(PAGE, 109, 164, true), PAGE);
    }

    @Test public void acceptsCompletePageCloseToFrameEdge() {
        int[] nearEdge = {14, 13, 117, 12, 140, 177, 2, 181};
        assertCorners(detect(nearEdge, 190, 61, true), nearEdge);
    }

    @Test public void rejectsCutOffPageAndBlankFrames() {
        assertNull(detect(new int[]{-16, 25, 115, 33, 127, 167, -10, 175}, 210, 60, false));
        assertNull(detect(PAGE, 100, 100, false));
    }

    @Test public void waitsForSteadyConsecutiveFramesBeforeCapturing() {
        DocumentCorners.Quad fixed = detect(PAGE, 195, 67, true);
        int[] shifted = PAGE.clone();
        for (int i = 0; i < shifted.length; i += 2) shifted[i] += 9;
        DocumentCorners.Quad moved = detect(shifted, 195, 67, true);
        assertNotNull(fixed);
        assertNotNull(moved);
        DocumentCorners.Stability stability = new DocumentCorners.Stability();
        assertFalse(stability.observe(fixed, 1000));
        assertFalse(stability.observe(fixed, 1200));
        assertFalse(stability.observe(moved, 1400));
        assertFalse(stability.observe(moved, 1600));
        assertFalse(stability.observe(null, 1800));
        assertFalse(stability.observe(fixed, 2000));
        assertFalse(stability.observe(fixed, 2200));
        assertFalse(stability.observe(fixed, 2400));
        assertFalse(stability.observe(fixed, 2600));
        assertTrue(stability.observe(fixed, 2800));
        assertFalse(stability.observe(fixed, 3600));
    }

    private static void assertCorners(DocumentCorners.Quad found, int[] expected) {
        assertNotNull(found);
        for (int i = 0; i < 4; i++) {
            assertEquals(expected[i * 2], found.x(i) * (WIDTH - 1), 4);
            assertEquals(expected[i * 2 + 1], found.y(i) * (HEIGHT - 1), 4);
        }
    }

    private static DocumentCorners.Quad detect(int[] corners, int paper, int background, boolean print) {
        byte[] luma = new byte[WIDTH * HEIGHT];
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                boolean inside = true;
                for (int i = 0; i < 4; i++) {
                    int a = i * 2;
                    int b = (a + 2) % 8;
                    if ((corners[b] - corners[a]) * (y - corners[a + 1])
                            < (corners[b + 1] - corners[a + 1]) * (x - corners[a])) inside = false;
                }
                int value = inside ? paper : background;
                if (print && inside && x > 38 && x < 106 && y > 49 && y < 152 && y % 12 < 3
                        && (x + y) % 13 > 1) value -= 56;
                int noise = (x * 17 + y * 3) % 11 - 5;
                luma[y * WIDTH + x] = (byte) (value + noise);
            }
        }
        return DocumentCorners.detect(luma, WIDTH, HEIGHT);
    }
}
