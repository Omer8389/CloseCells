package com.closecells.app;

import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.os.Build;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

final class VideoFrames {
    static List<Bitmap> load(File file, int duration, int count) {
        List<Bitmap> result = new ArrayList<>(count);
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getPath());
            // Older devices decode full frames through this API. Keep those requests to a minimum.
            int samples = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 ? count : 3;
            for (int index = 0; index < samples; index++) {
                if (Thread.currentThread().isInterrupted()) break;
                long timeUs = (long) duration * 1000 * (2 * index + 1) / (2 * samples);
                Bitmap frame;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    frame = retriever.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 140, 100);
                } else {
                    Bitmap full = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
                    frame = full == null ? null : Bitmap.createScaledBitmap(full, 140, 100, true);
                    if (full != null && frame != full) full.recycle();
                }
                result.add(frame);
            }
        } catch (RuntimeException ignored) {
            // The timeline can still trim and seek if thumbnails are unavailable.
        } finally {
            try { retriever.release(); } catch (IOException | RuntimeException ignored) { }
        }
        return result;
    }
}
