package com.closecells.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfDocument;
import android.media.ExifInterface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;

final class DocumentPdf {
    private static final int A4_WIDTH = 595;
    private static final int A4_HEIGHT = 842;
    private static final float MARGIN = 18;

    static void write(List<File> sources, File output) throws IOException {
        boolean complete = false;
        try {
            for (int edge : new int[]{1600, 1280, 1024, 800, 640}) {
                attempt(sources, output, edge);
                if (output.length() > 0 && output.length() <= ChatContent.FILE_LIMIT) {
                    complete = true;
                    return;
                }
            }
            throw new IOException("PDF 8 MB sınırını aşıyor. Daha az sayfayla tekrar dene.");
        } finally {
            if (!complete) output.delete();
        }
    }

    private static void attempt(List<File> sources, File output, int edge) throws IOException {
        PdfDocument pdf = new PdfDocument();
        try {
            Paint filter = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
            for (int i = 0; i < sources.size(); i++) {
                Bitmap bitmap = readPage(sources.get(i), edge);
                boolean landscape = bitmap.getWidth() > bitmap.getHeight();
                int width = landscape ? A4_HEIGHT : A4_WIDTH;
                int height = landscape ? A4_WIDTH : A4_HEIGHT;
                PdfDocument.Page page = pdf.startPage(new PdfDocument.PageInfo.Builder(width, height, i + 1).create());
                try {
                    float scale = Math.min((width - MARGIN * 2) / bitmap.getWidth(),
                            (height - MARGIN * 2) / bitmap.getHeight());
                    float imageWidth = bitmap.getWidth() * scale;
                    float imageHeight = bitmap.getHeight() * scale;
                    float x = (width - imageWidth) / 2;
                    float y = (height - imageHeight) / 2;
                    page.getCanvas().drawColor(Color.WHITE);
                    page.getCanvas().drawBitmap(bitmap, null, new RectF(x, y, x + imageWidth, y + imageHeight), filter);
                } finally {
                    pdf.finishPage(page);
                }
            }
            try (FileOutputStream out = new FileOutputStream(output)) {
                pdf.writeTo(out);
            }
        } finally {
            pdf.close();
        }
    }

    static Bitmap readPage(File file, int maxEdge) throws IOException {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getPath(), options);
        int largest = Math.max(options.outWidth, options.outHeight);
        if (largest <= 0) throw new IOException("Belge fotoğrafı okunamadı.");
        options.inSampleSize = 1;
        while (largest / options.inSampleSize > maxEdge * 2) options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        ExifInterface exif = new ExifInterface(file.getPath());
        Bitmap source = BitmapFactory.decodeFile(file.getPath(), options);
        if (source == null) throw new IOException("Belge fotoğrafı okunamadı.");
        Matrix transform = orientation(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL));
        float scale = Math.min(1f, (float) maxEdge / Math.max(source.getWidth(), source.getHeight()));
        transform.postScale(scale, scale);
        Bitmap page = Bitmap.createBitmap(source, 0, 0, source.getWidth(), source.getHeight(), transform, true);
        if (source != page) source.recycle();
        return page;
    }

    private static Matrix orientation(int orientation) {
        Matrix transform = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90: transform.setRotate(90); break;
            case ExifInterface.ORIENTATION_ROTATE_180: transform.setRotate(180); break;
            case ExifInterface.ORIENTATION_ROTATE_270: transform.setRotate(270); break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: transform.setScale(-1, 1); break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: transform.setScale(1, -1); break;
            case ExifInterface.ORIENTATION_TRANSPOSE: transform.setRotate(90); transform.postScale(-1, 1); break;
            case ExifInterface.ORIENTATION_TRANSVERSE: transform.setRotate(270); transform.postScale(-1, 1); break;
            default: break;
        }
        return transform;
    }
}
