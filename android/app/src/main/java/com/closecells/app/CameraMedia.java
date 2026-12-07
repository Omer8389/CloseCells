package com.closecells.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class CameraMedia {
    static final String ID = "camera-media-id";
    static final String VIDEO = "camera-media-video";
    static final String LARGE_VIDEO = "camera-media-large-video";

    static File source(Context context, String id) {
        return AttachmentFiles.file(context, id, ".capture");
    }

    static File edited(Context context, String id, boolean video) {
        return AttachmentFiles.file(context, id, video ? ".edit.mp4" : ".edit.jpg");
    }

    static String mime(boolean video) {
        return video ? "video/mp4" : "image/jpeg";
    }

    static String name(boolean video) {
        return "CloseCells-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT))
                + (video ? ".mp4" : ".jpg");
    }

    static void populate(ContentResolver resolver, File file, Intent data, boolean video) throws IOException {
        if (file.length() > 0) return;
        if (data != null && data.getData() != null) {
            try (InputStream input = resolver.openInputStream(data.getData())) {
                if (input != null) Files.copy(input, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException | SecurityException failure) {
                if (video) throw failure;
                file.delete();
            }
        }
        if (file.length() > 0) return;
        Bundle extras = data == null ? null : data.getExtras();
        if (!video && extras != null && extras.get("data") instanceof Bitmap thumbnail) {
            try (FileOutputStream output = new FileOutputStream(file)) {
                if (thumbnail.compress(Bitmap.CompressFormat.JPEG, 95, output)) return;
            }
        }
        throw new IOException(video ? "Kamera video dosyası döndürmedi." : "Kamera fotoğraf dosyası döndürmedi.");
    }

    static VideoInfo videoInfo(File file) throws IOException {
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            retriever.setDataSource(file.getPath());
            String video = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO);
            String duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (!"yes".equals(video) || duration == null) throw new IOException("Video okunamadı.");
            long millis = Long.parseLong(duration);
            if (millis <= 0 || millis > Integer.MAX_VALUE) throw new IOException("Video süresi okunamadı.");
            int width = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            if (width <= 0 || height <= 0) throw new IOException("Video boyutu okunamadı.");
            String angle = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION);
            boolean turned = angle != null && Integer.parseInt(angle) % 180 != 0;
            return new VideoInfo((int) millis, turned ? height : width, turned ? width : height,
                    "video/mp4".equals(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)));
        } finally {
            retriever.release();
        }
    }

    record VideoInfo(int duration, int width, int height, boolean mp4) { }

    static void saveToGallery(ContentResolver resolver, File file, boolean video) throws IOException {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw new IOException("Dosya konumu gerekli.");
        String volume = MediaStore.VOLUME_EXTERNAL_PRIMARY;
        Uri collection = video ? MediaStore.Video.Media.getContentUri(volume) : MediaStore.Images.Media.getContentUri(volume);
        ContentValues properties = new ContentValues();
        properties.put(MediaStore.MediaColumns.DISPLAY_NAME, name(video));
        properties.put(MediaStore.MediaColumns.MIME_TYPE, mime(video));
        properties.put(MediaStore.MediaColumns.RELATIVE_PATH, (video ? "Movies" : "Pictures") + "/CloseCells");
        properties.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri item = resolver.insert(collection, properties);
        if (item == null) throw new IOException("Galeriye kaydedilemedi.");
        boolean complete = false;
        try {
            copyTo(resolver, file, item);
            properties.clear();
            properties.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(item, properties, null, null) != 1) throw new IOException("Galeriye kaydedilemedi.");
            complete = true;
        } finally {
            if (!complete) resolver.delete(item, null, null);
        }
    }

    static void copyTo(ContentResolver resolver, File file, Uri target) throws IOException {
        try (OutputStream output = resolver.openOutputStream(target, "w")) {
            if (output == null) throw new IOException("Hedef dosya açılamadı.");
            Files.copy(file.toPath(), output);
        }
    }
}
