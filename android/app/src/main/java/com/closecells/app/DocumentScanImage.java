package com.closecells.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

final class DocumentScanImage {
    private static final int MAX_SCAN_EDGE = 2400;
    private static final Paint FILTER = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

    static int analysisSize(int length, int longest) {
        return Math.max(1, Math.round((float) DocumentCorners.ANALYSIS_EDGE * length / longest));
    }

    static byte[] samplePreview(byte[] nv21, int width, int height, int smallWidth, int smallHeight) {
        byte[] luma = new byte[smallWidth * smallHeight];
        for (int y = 0; y < smallHeight; y++) {
            int row = y * height / smallHeight * width;
            for (int x = 0; x < smallWidth; x++) {
                luma[y * smallWidth + x] = nv21[row + x * width / smallWidth];
            }
        }
        return luma;
    }

    static void save(File target, byte[] jpeg, DocumentCorners.Quad guide, float guideAspect, int rotation)
            throws IOException {
        if (jpeg == null || jpeg.length == 0) throw new IOException("Belge fotoğrafı okunamadı.");
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
        int edge = Math.max(options.outWidth, options.outHeight);
        options.inSampleSize = 1;
        while (edge / options.inSampleSize > MAX_SCAN_EDGE * 2) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        Bitmap source = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
        if (source == null) throw new IOException("Belge fotoğrafı okunamadı.");
        Bitmap cropped = source;
        Bitmap upright = source;
        try {
            DocumentCorners.Quad corners = detect(source);
            float photoAspect = (float) source.getWidth() / source.getHeight();
            if (corners == null && guide != null && Math.abs(photoAspect - guideAspect) < .025f) {
                corners = guide;
            }
            if (corners != null) cropped = crop(source, corners);
            Matrix transform = new Matrix();
            transform.setRotate(rotation);
            float scale = Math.min(1f, (float) MAX_SCAN_EDGE / Math.max(cropped.getWidth(), cropped.getHeight()));
            transform.postScale(scale, scale);
            upright = Bitmap.createBitmap(cropped, 0, 0, cropped.getWidth(), cropped.getHeight(), transform, true);
            try (FileOutputStream output = new FileOutputStream(target)) {
                if (!upright.compress(Bitmap.CompressFormat.JPEG, 94, output)) {
                    throw new IOException("Belge sayfası kaydedilemedi.");
                }
            }
        } finally {
            if (upright != cropped && upright != source) upright.recycle();
            if (cropped != source) cropped.recycle();
            source.recycle();
        }
    }

    private static DocumentCorners.Quad detect(Bitmap source) {
        int longest = Math.max(source.getWidth(), source.getHeight());
        int width = analysisSize(source.getWidth(), longest);
        int height = analysisSize(source.getHeight(), longest);
        Bitmap thumbnail = Bitmap.createScaledBitmap(source, width, height, true);
        int[] pixels = new int[width * height];
        try {
            thumbnail.getPixels(pixels, 0, width, 0, 0, width, height);
        } finally {
            if (thumbnail != source) thumbnail.recycle();
        }
        byte[] luma = new byte[pixels.length];
        for (int i = 0; i < pixels.length; i++) {
            int pixel = pixels[i];
            luma[i] = (byte) ((77 * ((pixel >> 16) & 255) + 150 * ((pixel >> 8) & 255) + 29 * (pixel & 255)) >> 8);
        }
        return DocumentCorners.detect(luma, width, height);
    }

    private static Bitmap crop(Bitmap source, DocumentCorners.Quad corners) {
        float[] from = new float[8];
        float centerX = 0;
        float centerY = 0;
        for (int i = 0; i < 4; i++) {
            from[2 * i] = corners.x(i) * (source.getWidth() - 1);
            from[2 * i + 1] = corners.y(i) * (source.getHeight() - 1);
            centerX += from[2 * i] / 4;
            centerY += from[2 * i + 1] / 4;
        }
        // Keep a thin margin around the detected sheet so downsampling cannot clip the edge.
        for (int i = 0; i < 4; i++) {
            float x = from[2 * i];
            float y = from[2 * i + 1];
            from[2 * i] = Math.max(0, Math.min(source.getWidth() - 1, x + (x - centerX) * .012f));
            from[2 * i + 1] = Math.max(0, Math.min(source.getHeight() - 1, y + (y - centerY) * .012f));
        }
        double width = (edge(from, 0, 1) + edge(from, 2, 3)) / 2;
        double height = (edge(from, 1, 2) + edge(from, 3, 0)) / 2;
        double scale = Math.min(1, MAX_SCAN_EDGE / Math.max(width, height));
        int outWidth = Math.max(1, (int) Math.round(width * scale));
        int outHeight = Math.max(1, (int) Math.round(height * scale));
        Matrix perspective = new Matrix();
        float[] to = {0, 0, outWidth, 0, outWidth, outHeight, 0, outHeight};
        if (!perspective.setPolyToPoly(from, 0, to, 0, 4)) return source;
        Bitmap corrected = Bitmap.createBitmap(outWidth, outHeight, Bitmap.Config.ARGB_8888);
        new Canvas(corrected).drawBitmap(source, perspective, FILTER);
        return corrected;
    }

    private static double edge(float[] points, int first, int second) {
        return Math.hypot(points[2 * first] - points[2 * second], points[2 * first + 1] - points[2 * second + 1]);
    }
}
