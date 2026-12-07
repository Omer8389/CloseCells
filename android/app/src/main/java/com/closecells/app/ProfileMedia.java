package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.PopupMenu;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class ProfileMedia {
    private static final int PICK_PHOTO = 131;
    private static final int PICK_VIDEO = 132;
    private static final int PORTRAIT_BACKGROUND = 0xFF37675A;
    private static final int HALO = 0x555AF5A5;
    private static final int RING = 0xFFA8FFCF;
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor();

    private final Activity activity;
    private final SharedPreferences state;
    private final File photo;
    private final File video;
    private final Path staged;
    private FrameLayout outerRing;
    private FrameLayout innerRing;
    private ImageView image;
    private Bitmap portrait;
    private boolean videoAvailable;
    private boolean iconLoadRequested;
    private AlertDialog playback;

    ProfileMedia(Activity activity, SharedPreferences state) {
        this.activity = activity;
        this.state = state;
        photo = ProfileSync.localFile(activity, "i");
        video = ProfileSync.localFile(activity, "v");
        staged = photo.toPath().resolveSibling("pending-import");
    }

    View homeIcon() {
        outerRing = new FrameLayout(activity);
        outerRing.setFocusable(true);
        outerRing.setForeground(new RippleDrawable(ColorStateList.valueOf(0x44FFFFFF), null, oval(Color.WHITE)));
        outerRing.setOnClickListener(view -> showOptions());

        innerRing = new FrameLayout(activity);
        outerRing.addView(innerRing, new FrameLayout.LayoutParams(dp(43), dp(43), Gravity.CENTER));
        image = new ImageView(activity);
        image.setBackground(oval(PORTRAIT_BACKGROUND));
        image.setClipToOutline(true);
        image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        innerRing.addView(image, new FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER));
        renderIcon();
        if (!iconLoadRequested) {
            iconLoadRequested = true;
            WORKER.execute(() -> {
                try {
                    Files.deleteIfExists(staged);
                } catch (IOException | SecurityException error) {
                    Log.w("CloseCellsProfile", "Could not remove an interrupted profile import", error);
                }
                readIcon();
            });
        }
        return outerRing;
    }

    private void renderIcon() {
        if (outerRing == null) return;
        outerRing.setBackground(videoAvailable ? ring(HALO, 4) : null);
        innerRing.setBackground(videoAvailable ? ring(RING, 2) : null);
        outerRing.setContentDescription(videoAvailable ? "Profilim, video var" : "Profilim");
        outerRing.setTooltipText("Profilim");
        if (portrait == null) {
            int inset = dp(8);
            image.setPadding(inset, inset, inset, inset);
            image.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            image.setImageResource(R.drawable.ic_attach_person);
        } else {
            image.setPadding(0, 0, 0, 0);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setImageBitmap(portrait);
        }
    }

    private void readIcon() {
        boolean withVideo = video.isFile();
        Bitmap thumbnail = photo.isFile() ? BitmapFactory.decodeFile(photo.getPath()) : null;
        if (thumbnail == null && withVideo) thumbnail = AttachmentPreviews.decode(video, true);
        Bitmap icon = thumbnail;
        activity.runOnUiThread(() -> {
            if (!isOpen()) return;
            portrait = icon;
            videoAvailable = withVideo;
            renderIcon();
        });
    }

    private void showOptions() {
        boolean hasPhoto = photo.isFile();
        boolean hasVideo = video.isFile();
        PopupMenu menu = new PopupMenu(activity, outerRing);
        if (hasVideo) addOption(menu, "Videoyu izle", () -> watchVideo(video, "Profil videosu"));
        addOption(menu, hasPhoto ? "Fotoğrafı değiştir" : "Fotoğraf ekle", () -> pick(false));
        addOption(menu, hasVideo ? "Videoyu değiştir" : "Video ekle", () -> pick(true));
        if (hasPhoto) addOption(menu, "Fotoğrafı kaldır", () -> remove(photo));
        if (hasVideo) addOption(menu, "Videoyu kaldır", () -> remove(video));
        menu.show();
    }

    private static void addOption(PopupMenu menu, String label, Runnable action) {
        menu.getMenu().add(label).setOnMenuItemClickListener(item -> {
            action.run();
            return true;
        });
    }

    private void pick(boolean chooseVideo) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(chooseVideo ? "video/*" : "image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            activity.startActivityForResult(intent, chooseVideo ? PICK_VIDEO : PICK_PHOTO);
        } catch (ActivityNotFoundException unavailable) {
            toast("Dosya seçici açılamadı.");
        }
    }

    boolean result(int request, int result, Intent data) {
        if (request != PICK_PHOTO && request != PICK_VIDEO) return false;
        if (result != Activity.RESULT_OK || data == null || data.getData() == null) return true;
        boolean pickedVideo = request == PICK_VIDEO;
        Uri uri = data.getData();
        WORKER.execute(() -> {
            try {
                save(uri, pickedVideo);
                ProfileSync.localChanged(state, pickedVideo ? "v" : "i");
                readIcon();
                if (pickedVideo && video.length() > ChatContent.FILE_LIMIT) {
                    toast("Profil videosu kaydedildi. 8 MB üzeri videolar Sadece P2P yoluyla paylaşılır.");
                } else {
                    toast(pickedVideo ? "Profil videosu kaydedildi." : "Profil fotoğrafı kaydedildi.");
                }
            } catch (IOException | RuntimeException failure) {
                toast(pickedVideo ? "Profil videosu eklenemedi." : "Profil fotoğrafı eklenemedi.");
            }
        });
        return true;
    }

    private void save(Uri uri, boolean pickedVideo) throws IOException {
        Path destination = (pickedVideo ? video : photo).toPath();
        Files.createDirectories(destination.getParent());
        try {
            try (InputStream input = activity.getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Profile file could not be opened");
                Files.copy(input, staged, StandardCopyOption.REPLACE_EXISTING);
            }
            if (pickedVideo) {
                validateVideo(staged);
            } else {
                Bitmap bitmap = AttachmentPreviews.decode(staged.toFile(), false);
                if (bitmap == null) throw new IOException("Profile photo could not be decoded");
                try (OutputStream output = Files.newOutputStream(staged)) {
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        throw new IOException("Profile photo could not be saved");
                    }
                } finally {
                    bitmap.recycle();
                }
            }
            Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    private static void validateVideo(Path path) throws IOException {
        MediaMetadataRetriever metadata = new MediaMetadataRetriever();
        try {
            metadata.setDataSource(path.toString());
            if (!"yes".equals(metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))) {
                throw new IOException("The selected file has no video track");
            }
        } finally {
            metadata.release();
        }
    }

    private void remove(File file) {
        WORKER.execute(() -> {
            try {
                Files.deleteIfExists(file.toPath());
                ProfileSync.localChanged(state, file.equals(video) ? "v" : "i");
                readIcon();
            } catch (IOException | SecurityException failure) {
                toast("Profil dosyası kaldırılamadı.");
            }
        });
    }

    View contactIcon(String peer, String name, View fallback, AttachmentPreviews previews) {
        File peerPhoto = remoteFile(peer, "i");
        File peerVideo = remoteFile(peer, "v");
        FrameLayout icon = new FrameLayout(activity);
        icon.addView(fallback, new FrameLayout.LayoutParams(-1, -1));
        if (peerPhoto != null || peerVideo != null) {
            ImageView picture = new ImageView(activity);
            picture.setBackground(oval(peerVideo == null ? 0xFFDBEFE6 : RING));
            picture.setClipToOutline(true);
            picture.setScaleType(ImageView.ScaleType.CENTER_CROP);
            picture.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            if (peerVideo != null) picture.setPadding(dp(2), dp(2), dp(2), dp(2));
            icon.addView(picture, new FrameLayout.LayoutParams(-1, -1));
            previews.load(peerPhoto == null ? peerVideo : peerPhoto, peerPhoto == null, picture);
        }
        icon.setContentDescription(name + " · Profili aç");
        icon.setTooltipText("Profili aç");
        icon.setFocusable(true);
        icon.setForeground(new RippleDrawable(ColorStateList.valueOf(0x440C6754), null, oval(Color.WHITE)));
        icon.setOnClickListener(view -> showContact(peer, name, previews));
        return icon;
    }

    private File remoteFile(String peer, String slot) {
        String id = ProfileSync.remoteId(state, peer, slot);
        return id.isEmpty() || AttachmentFiles.ready(activity, id) == null
                ? null : AttachmentFiles.file(activity, id, ".ready");
    }

    private void showContact(String peer, String name, AttachmentPreviews previews) {
        File peerPhoto = remoteFile(peer, "i");
        File peerVideo = remoteFile(peer, "v");
        AlertDialog.Builder dialog = new AlertDialog.Builder(activity)
                .setTitle(name).setNegativeButton("Kapat", null);
        if (peerPhoto == null && peerVideo == null) {
            dialog.setMessage("Profil fotoğrafı veya videosu henüz paylaşılmadı.").show();
            return;
        }
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(20), dp(12), dp(20), 0);
        ImageView image = new ImageView(activity);
        image.setContentDescription(peerPhoto == null ? "Profil videosu önizlemesi" : "Profil fotoğrafı");
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        panel.addView(image, new LinearLayout.LayoutParams(-1, dp(230)));
        if (peerPhoto != null) previews.load(peerPhoto, false, image);
        else previews.load(peerVideo, true, image);
        if (peerVideo != null) {
            Button play = new Button(activity);
            play.setAllCaps(false);
            play.setText("Profil videosunu izle");
            play.setOnClickListener(view -> watchVideo(peerVideo, name));
            panel.addView(play, new LinearLayout.LayoutParams(-1, dp(48)));
        }
        dialog.setView(panel).show();
    }

    private void watchVideo(File source, String title) {
        FrameLayout player = new FrameLayout(activity);
        player.setBackgroundColor(Color.BLACK);
        VideoView screen = new VideoView(activity);
        player.addView(screen, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        FrameLayout panel = new FrameLayout(activity);
        panel.addView(player, new FrameLayout.LayoutParams(-1, dp(280)));
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(title)
                .setView(panel).setPositiveButton("Kapat", null).create();
        MediaController controls = new MediaController(activity);
        screen.setMediaController(controls);
        screen.setOnPreparedListener(media -> screen.start());
        screen.setOnErrorListener((media, what, extra) -> {
            toast("Profil videosu oynatılamadı.");
            dialog.dismiss();
            return true;
        });
        dialog.setOnDismissListener(ignored -> {
            controls.hide();
            screen.stopPlayback();
            if (playback == dialog) playback = null;
        });
        playback = dialog;
        dialog.show();
        screen.setVideoPath(source.getPath());
    }

    void stopWatching() {
        if (playback != null) playback.dismiss();
    }

    private void toast(String message) {
        activity.runOnUiThread(() -> {
            if (isOpen()) Toast.makeText(activity, message, Toast.LENGTH_SHORT).show();
        });
    }

    private boolean isOpen() { return !activity.isFinishing() && !activity.isDestroyed(); }

    private GradientDrawable ring(int color, int width) {
        GradientDrawable ring = oval(Color.TRANSPARENT);
        ring.setStroke(dp(width), color);
        return ring;
    }

    private static GradientDrawable oval(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
