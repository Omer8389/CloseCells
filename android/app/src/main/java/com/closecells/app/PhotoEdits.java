package com.closecells.app;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

final class PhotoEdits {
    static Bitmap preview(Bitmap source, MediaEdits.Pixels pixels) {
        if (!pixels.changed()) return source;
        Bitmap copy = source.copy(Bitmap.Config.ARGB_8888, true);
        applyPixels(copy, pixels);
        return copy;
    }

    static void save(File original, File result, MediaEdits edits, boolean limitForChat) throws IOException {
        Bitmap image = DocumentPdf.readPage(original, 3200);
        Bitmap edited = null;
        try {
            MediaEdits.Crop crop = MediaEdits.crop(image.getWidth(), image.getHeight(), edits.rotation, edits.frame);
            edited = Bitmap.createBitmap(crop.width(), crop.height(), Bitmap.Config.ARGB_8888);
            RectF bounds = new RectF(0, 0, edited.getWidth(), edited.getHeight());
            Canvas canvas = new Canvas(edited);
            drawImage(canvas, image, edits, bounds);
            image.recycle();
            applyPixels(edited, edits.pixels());
            vignette(canvas, edits, bounds);
            if (!edits.caption.isEmpty()) {
                Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
                EditCaption.draw(canvas, EditCaption.layout(edits.captionTrack(), bounds, textPaint), textPaint);
            }

            int[] qualities = limitForChat ? new int[]{94, 86, 76, 65} : new int[]{94};
            for (int quality : qualities) {
                try (FileOutputStream output = new FileOutputStream(result)) {
                    if (!edited.compress(Bitmap.CompressFormat.JPEG, quality, output)) {
                        throw new IOException("Fotoğraf kaydedilemedi.");
                    }
                }
                if (result.length() > 0 && (!limitForChat || result.length() <= ChatContent.FILE_LIMIT)) return;
            }
            throw new IOException("Fotoğraf kaydedilemedi veya 8 MB sınırını aşıyor.");
        } finally {
            if (edited != null) edited.recycle();
            image.recycle();
        }
    }

    static RectF fit(Bitmap input, MediaEdits edits, float width, float height) {
        MediaEdits.Crop crop = MediaEdits.crop(input.getWidth(), input.getHeight(), edits.rotation, edits.frame);
        float scale = Math.min(width / crop.width(), height / crop.height());
        float x = (width - crop.width() * scale) / 2;
        float y = (height - crop.height() * scale) / 2;
        return new RectF(x, y, width - x, height - y);
    }

    static void drawImage(Canvas canvas, Bitmap input, MediaEdits edits, RectF box) {
        Matrix transform = new Matrix();
        transform.setRotate(edits.rotation);
        RectF turned = new RectF(0, 0, input.getWidth(), input.getHeight());
        transform.mapRect(turned);
        MediaEdits.Crop crop = MediaEdits.crop(input.getWidth(), input.getHeight(), edits.rotation, edits.frame);
        double angle = Math.toRadians(edits.straighten);
        double cos = Math.abs(Math.cos(angle));
        double sin = Math.abs(Math.sin(angle));
        double neededWidth = crop.width() * cos + crop.height() * sin;
        double neededHeight = crop.width() * sin + crop.height() * cos;
        float cover = (float) Math.max(1, Math.max(neededWidth / turned.width(), neededHeight / turned.height()));
        float zoom = cover * edits.zoom;
        float dx = Math.max(0, (turned.width() - (float) neededWidth / zoom) / 2);
        float dy = Math.max(0, (turned.height() - (float) neededHeight / zoom) / 2);
        transform.postTranslate(-turned.centerX() + edits.panX * dx, -turned.centerY() + edits.panY * dy);
        transform.postRotate(edits.straighten);
        float scale = box.width() / crop.width() * zoom;
        transform.postScale(scale, scale);
        transform.postTranslate(box.centerX(), box.centerY());
        int state = canvas.save();
        canvas.clipRect(box);
        canvas.drawBitmap(input, transform, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
        canvas.restoreToCount(state);
    }

    static void vignette(Canvas canvas, MediaEdits edits, RectF box) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        if (edits.vignette > 0) {
            int state = canvas.save();
            canvas.translate(box.centerX(), box.centerY());
            canvas.scale(box.width() / 2, box.height() / 2);
            int edge = Math.round(edits.vignette * 1.65f) << 24;
            paint.setShader(new RadialGradient(0, 0, 1.35f, new int[]{0, 0, edge},
                    new float[]{0, .40f, 1}, Shader.TileMode.CLAMP));
            canvas.drawRect(-1, -1, 1, 1, paint);
            canvas.restoreToCount(state);
            paint.setShader(null);
        }
    }

    private static void applyPixels(Bitmap bitmap, MediaEdits.Pixels edits) {
        if (!edits.changed()) return;
        PhotoTone tone = new PhotoTone(edits);
        int width = bitmap.getWidth();
        int height = bitmap.getHeight();
        int[] previous = new int[width];
        int[] current = new int[width];
        int[] next = new int[width];
        int[] output = new int[width];
        bitmap.getPixels(current, 0, width, 0, 0, width, 1);
        for (int y = 0; y < height; y++) {
            if (tone.sharpen() && y + 1 < height) bitmap.getPixels(next, 0, width, 0, y + 1, width, 1);
            for (int x = 0; x < width; x++) {
                int pixel = current[x];
                output[x] = tone.sharpen()
                        ? tone.color(pixel, current[Math.max(0, x - 1)], current[Math.min(width - 1, x + 1)],
                            y == 0 ? pixel : previous[x], y + 1 == height ? pixel : next[x])
                        : tone.color(pixel, pixel, pixel, pixel, pixel);
            }
            bitmap.setPixels(output, 0, width, 0, y, width, 1);
            int[] free = previous;
            previous = current;
            current = next;
            next = free;
            if (!tone.sharpen() && y + 1 < height) bitmap.getPixels(current, 0, width, 0, y + 1, width, 1);
        }
    }
}
