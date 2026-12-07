package com.closecells.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.decoder.Decoder;
import org.junit.Test;

public class DownloadQrTest {
    @Test
    public void qrDecodesToTheStableGitHubDownloadUrl() throws Exception {
        BitMatrix matrix = DownloadQr.matrix();
        int[] bounds = matrix.getEnclosingRectangle();
        assertEquals(4, bounds[0]);
        assertEquals(4, bounds[1]);
        boolean[][] symbol = new boolean[bounds[3]][bounds[2]];
        for (int y = 0; y < bounds[3]; y++) {
            for (int x = 0; x < bounds[2]; x++) symbol[y][x] = matrix.get(x + bounds[0], y + bounds[1]);
        }
        assertFalse(matrix.get(0, 0));
        assertEquals("https://github.com/Omer8389/CloseCells/releases/latest/download/CloseCells.apk",
                new Decoder().decode(symbol).getText());
    }
}
