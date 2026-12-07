package com.closecells.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;

import androidx.media3.common.VideoFrameProcessingException;
import androidx.media3.common.util.Size;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.effect.BitmapOverlay;
import androidx.media3.effect.OverlaySettings;

@UnstableApi
final class VideoCaption extends BitmapOverlay {
    private final CaptionTrack caption;
    private final CaptionTrack.Range range;
    private Bitmap bitmap;
    private OverlaySettings visible;
    private OverlaySettings hidden;

    VideoCaption(CaptionTrack caption, CaptionTrack.Range range) {
        this.caption = caption;
        this.range = range;
    }

    @Override public void configure(Size videoSize) {
        float width = videoSize.getWidth();
        float height = videoSize.getHeight();
        RectF frame = new RectF(0, 0, width, height);
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        EditCaption.Layout layout = EditCaption.layout(caption, frame, paint);
        int bitmapWidth = Math.max(1, (int) Math.ceil(layout.width()));
        int bitmapHeight = Math.max(1, (int) Math.ceil(layout.height()));
        bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888);
        EditCaption.draw(new Canvas(bitmap), layout.at(bitmapWidth / 2f, bitmapHeight / 2f), paint);
        float x = layout.x() * 2 / width - 1;
        float y = 1 - layout.y() * 2 / height;
        visible = settings(x, y, 1);
        hidden = settings(x, y, 0);
    }

    private static OverlaySettings settings(float x, float y, float alpha) {
        return new OverlaySettings.Builder().setAlphaScale(alpha)
                .setBackgroundFrameAnchor(x, y).build();
    }

    @Override public Bitmap getBitmap(long presentationTimeUs) { return bitmap; }

    @Override public OverlaySettings getOverlaySettings(long presentationTimeUs) {
        return range.containsUs(presentationTimeUs) ? visible : hidden;
    }

    @Override public void release() throws VideoFrameProcessingException {
        try {
            super.release();
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }
}
