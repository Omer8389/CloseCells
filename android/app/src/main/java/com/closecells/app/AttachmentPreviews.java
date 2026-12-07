package com.closecells.app;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.media.MediaMetadataRetriever;
import android.media.ThumbnailUtils;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AttachmentPreviews {
    private static final int MAX_EDGE = 640;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<File, List<WeakReference<ImageView>>> pending = new HashMap<>();
    private final LruCache<File, Optional<Bitmap>> cache = new LruCache<>(10 * 1024) {
        @Override protected int sizeOf(File file, Optional<Bitmap> preview) {
            return preview.map(bitmap -> Math.max(1, bitmap.getAllocationByteCount() / 1024)).orElse(64);
        }
    };

    void load(File file, boolean video, ImageView target) {
        Optional<Bitmap> cached = cache.get(file);
        if (cached != null) {
            cached.ifPresent(target::setImageBitmap);
            return;
        }
        List<WeakReference<ImageView>> targets = pending.get(file);
        if (targets != null) {
            targets.removeIf(reference -> reference.get() == null);
            targets.add(new WeakReference<>(target));
            return;
        }
        List<WeakReference<ImageView>> waiting = new ArrayList<>();
        waiting.add(new WeakReference<>(target));
        pending.put(file, waiting);
        worker.execute(() -> {
            Bitmap preview = decode(file, video);
            main.post(() -> {
                List<WeakReference<ImageView>> current = pending.remove(file);
                if (current == null) return;
                cache.put(file, Optional.ofNullable(preview));
                if (preview == null) return;
                for (WeakReference<ImageView> reference : current) {
                    ImageView view = reference.get();
                    if (view != null) view.setImageBitmap(preview);
                }
            });
        });
    }

    static Bitmap decode(File file, boolean video) {
        try {
            if (video) {
                if (Build.VERSION.SDK_INT < 27) {
                    return ThumbnailUtils.createVideoThumbnail(file.getPath(), MediaStore.Video.Thumbnails.MICRO_KIND);
                }
                MediaMetadataRetriever retriever = new MediaMetadataRetriever();
                try {
                    retriever.setDataSource(file.getPath());
                    return retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                            MAX_EDGE, MAX_EDGE);
                } finally {
                    retriever.release();
                }
            }
            if (Build.VERSION.SDK_INT >= 28) {
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file), (decoder, info, source) -> {
                    int longest = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                    decoder.setTargetSampleSize(1 + (longest - 1) / MAX_EDGE);
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                });
            }
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > MAX_EDGE) {
                options.inSampleSize *= 2;
            }
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeFile(file.getPath(), options);
        } catch (IOException | RuntimeException invalid) {
            return null;
        }
    }

    void close() {
        pending.clear();
        cache.evictAll();
        worker.shutdownNow();
    }
}
