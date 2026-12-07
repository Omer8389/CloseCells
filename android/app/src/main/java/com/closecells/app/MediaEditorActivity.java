package com.closecells.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.MotionEvent;
import android.view.TextureView;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.SeekParameters;
import androidx.media3.transformer.Composition;
import androidx.media3.transformer.ExportException;
import androidx.media3.transformer.ExportResult;
import androidx.media3.transformer.ProgressHolder;
import androidx.media3.transformer.Transformer;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.List;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

@SuppressLint("UnsafeOptInUsageError")
public final class MediaEditorActivity extends Activity {
    private static final int CAPTURE = 1;
    private static final int CAMERA_PERMISSION = 2;
    private static final int SAVE_FILE = 3;
    private static final int INK = 0xFF112A25;
    private static final int BACKDROP = 0xFF091C18;
    private static final int MINT = 0xFF81E5CA;
    private static final int MUTED = 0xFFBBD4CD;

    private enum Tool {
        TRIM("Kes"), CROP("Kırp"), ROTATE("Döndür"), FILTER("Filtre"),
        LIGHT("Işık"), CONTRAST("Kontrast"), SATURATION("Doygunluk"), AUDIO("Ses"),
        QUALITY("Kalite"), RESET("Sıfırla"), WARMTH("Sıcaklık"), HIGHLIGHTS("Açık tonlar"),
        SHADOWS("Gölgeler"), VIGNETTE("Kenar koyuluğu"), SHARPEN("Keskinlik"),
        STRAIGHTEN("Hizala"), CAPTION("Yazı"), SPEED("Hız");

        final String label;
        Tool(String label) { this.label = label; }
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private final ExecutorService previews = Executors.newSingleThreadExecutor();
    private final Deque<MediaEdits.Snapshot> undo = new ArrayDeque<>();
    private final Deque<MediaEdits.Snapshot> redo = new ArrayDeque<>();
    private final MediaEdits edits = new MediaEdits();
    private final MediaEdits originalEdits = new MediaEdits();
    private final Map<Tool, Button> tabs = new EnumMap<>(Tool.class);
    private final ProgressHolder progress = new ProgressHolder();
    private final Runnable videoTick = this::pollVideo;
    private final Runnable exportTick = this::pollExport;
    private final Runnable videoEffects = this::refreshVideoEffects;

    private String id;
    private boolean video;
    private boolean allowLargeVideo;
    private boolean waitingCamera;
    private boolean choosingSaveFile;
    private boolean handedOff;
    private boolean busy;
    private boolean active;
    private boolean mediaReady;
    private boolean editing;
    private boolean previewEffects = true;
    private boolean renderingPhoto;
    private boolean adjustingSlider;
    private MediaEdits.VideoLook previewLook;
    private boolean scrubbing;
    private long lastScrubSeek;
    private MediaEdits.Pixels visiblePixels;
    private MediaEdits.Snapshot cachedExport;
    private List<Bitmap> thumbnails = Collections.emptyList();
    private int duration;
    private CameraMedia.VideoInfo videoInfo;
    private Tool selected = Tool.CROP;
    private Bitmap photo;
    private ExoPlayer player;
    private Transformer exporter;
    private int videoPosition;
    private FrameLayout preview;
    private TextureView texture;
    private PhotoPreview photoPreview;
    private CaptionLayer captionLayer;
    private LinearLayout inputOverlay;
    private EditText captionInput;
    private Button editButton;
    private VideoTimeline timeline;
    private TextView trimRange;
    private Button undoButton;
    private Button redoButton;
    private Button compare;
    private LinearLayout panel;
    private TextView status;
    private Button play;
    private Button save;
    private Button send;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        getWindow().setStatusBarColor(INK);
        getWindow().setNavigationBarColor(INK);
        getWindow().getDecorView().setSystemUiVisibility(0);
        allowLargeVideo = getIntent().getBooleanExtra(CameraMedia.LARGE_VIDEO, false);
        if (saved != null) {
            id = saved.getString(CameraMedia.ID);
            video = saved.getBoolean(CameraMedia.VIDEO);
            waitingCamera = saved.getBoolean("waiting-camera");
            choosingSaveFile = saved.getBoolean("choosing-save");
            editing = saved.getBoolean("editing", saved.getBoolean("review"));
            videoPosition = saved.getInt("video-position");
            restoreEdits(saved);
        }
        showModes();
        if (!waitingCamera && validId()) loadCapture(null, saved != null && saved.getBoolean("review"));
    }

    @Override protected void onResume() {
        super.onResume();
        active = true;
        if (video && duration > 0 && !busy && !choosingSaveFile) startPreview();
    }

    @Override protected void onPause() {
        active = false;
        releasePreview();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle saved) {
        saved.putString(CameraMedia.ID, id);
        saved.putBoolean(CameraMedia.VIDEO, video);
        saved.putBoolean("waiting-camera", waitingCamera);
        saved.putBoolean("choosing-save", choosingSaveFile);
        saved.putBoolean("review", mediaReady);
        saved.putBoolean("editing", editing);
        saved.putInt("video-position", player == null ? videoPosition : (int) player.getCurrentPosition());
        saved.putInt("rotation", edits.rotation);
        saved.putInt("frame", edits.frame.ordinal());
        saved.putInt("tone", edits.tone.ordinal());
        saved.putInt("brightness", edits.brightness);
        saved.putInt("contrast", edits.contrast);
        saved.putInt("saturation", edits.saturation);
        saved.putInt("warmth", edits.warmth);
        saved.putInt("highlights", edits.highlights);
        saved.putInt("shadows", edits.shadows);
        saved.putInt("vignette", edits.vignette);
        saved.putInt("sharpen", edits.sharpen);
        saved.putInt("strength", edits.filterStrength);
        saved.putInt("straighten", edits.straighten);
        saved.putFloat("zoom", edits.zoom);
        saved.putFloat("panX", edits.panX);
        saved.putFloat("panY", edits.panY);
        saved.putFloat("speed", edits.speed);
        saved.putString("caption", edits.caption);
        saved.putFloat("caption-x", edits.captionX);
        saved.putFloat("caption-y", edits.captionY);
        saved.putInt("caption-start", edits.captionStartMs);
        saved.putInt("caption-end", edits.captionEndMs);
        saved.putBoolean("mute", edits.mute);
        saved.putBoolean("compact", edits.compact);
        saved.putInt("start", edits.startMs);
        saved.putInt("end", edits.endMs);
        saved.putInt("selected", selected.ordinal());
        super.onSaveInstanceState(saved);
    }

    private void restoreEdits(Bundle saved) {
        edits.rotation = saved.getInt("rotation");
        edits.frame = MediaEdits.Frame.values()[saved.getInt("frame")];
        edits.tone = MediaEdits.Tone.values()[saved.getInt("tone")];
        edits.brightness = saved.getInt("brightness");
        edits.contrast = saved.getInt("contrast");
        edits.saturation = saved.getInt("saturation");
        edits.warmth = saved.getInt("warmth");
        edits.highlights = saved.getInt("highlights");
        edits.shadows = saved.getInt("shadows");
        edits.vignette = saved.getInt("vignette");
        edits.sharpen = saved.getInt("sharpen");
        edits.filterStrength = saved.getInt("strength", 100);
        edits.straighten = saved.getInt("straighten");
        edits.zoom = saved.getFloat("zoom", 1);
        edits.panX = saved.getFloat("panX");
        edits.panY = saved.getFloat("panY");
        edits.speed = saved.getFloat("speed", 1);
        edits.caption = saved.getString("caption", "");
        edits.captionX = saved.getFloat("caption-x", CaptionTrack.DEFAULT_X);
        edits.captionY = saved.getFloat("caption-y", CaptionTrack.DEFAULT_Y);
        edits.captionStartMs = saved.getInt("caption-start");
        edits.captionEndMs = saved.getInt("caption-end", Integer.MAX_VALUE);
        edits.mute = saved.getBoolean("mute");
        edits.compact = saved.getBoolean("compact");
        edits.startMs = saved.getInt("start");
        edits.endMs = saved.getInt("end");
        selected = Tool.values()[saved.getInt("selected")];
    }

    private void showModes() {
        LinearLayout root = screen("Kamera");
        LinearLayout options = new LinearLayout(this);
        options.setOrientation(LinearLayout.VERTICAL);
        options.setGravity(Gravity.CENTER);
        options.setPadding(dp(20), 0, dp(20), 0);
        root.addView(options, new LinearLayout.LayoutParams(-1, 0, 1));
        TextView heading = label("Ne çekmek istersin?", 23, Color.WHITE);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setGravity(Gravity.CENTER);
        options.addView(heading, new LinearLayout.LayoutParams(-1, dp(68)));
        for (boolean movie : new boolean[]{false, true}) {
            Button pick = pill(movie ? "Video çek" : "Fotoğraf çek", !movie, () -> requestCamera(movie));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, dp(56));
            size.topMargin = dp(10);
            options.addView(pick, size);
        }
        setContentView(root);
    }

    private void requestCamera(boolean movie) {
        if (busy || waitingCamera) return;
        video = movie;
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
            return;
        }
        openCamera();
    }

    private void openCamera() {
        id = UUID.randomUUID().toString();
        Uri output = AttachmentFiles.captureUri(this, id, video);
        try {
            if (!CameraMedia.source(this, id).createNewFile()) throw new IOException();
            Intent take = new Intent(video ? MediaStore.ACTION_VIDEO_CAPTURE : MediaStore.ACTION_IMAGE_CAPTURE)
                    .putExtra(MediaStore.EXTRA_OUTPUT, output)
                    .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (video) take.putExtra(MediaStore.EXTRA_VIDEO_QUALITY, 1);
            take.setClipData(ClipData.newRawUri(video ? "Video" : "Fotoğraf", output));
            waitingCamera = true;
            startActivityForResult(take, CAPTURE);
        } catch (IOException | ActivityNotFoundException | SecurityException failure) {
            waitingCamera = false;
            discardCapture();
            notice("Kamera açılamadı. Kamera uygulamasını ve iznini kontrol et.");
        }
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != CAMERA_PERMISSION) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) openCamera();
        else notice("Fotoğraf ve video çekmek için kamera izni gerekiyor.");
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == CAPTURE) {
            waitingCamera = false;
            if (!validId()) return;
            revokeUriPermission(AttachmentFiles.captureUri(this, id, video),
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (result == RESULT_OK) loadCapture(data, false);
            else discardCapture();
        } else if (request == SAVE_FILE) {
            choosingSaveFile = false;
            if (result == RESULT_OK && data != null && data.getData() != null && validId()) {
                copyFinished(CameraMedia.edited(this, id, video), data.getData());
            } else {
                if (validId()) CameraMedia.edited(this, id, video).delete();
                setBusy(false, "Kayıt iptal edildi");
            }
        }
    }

    private void loadCapture(Intent returned, boolean restore) {
        String captureId = id;
        boolean movie = video;
        File source = CameraMedia.source(this, captureId);
        busy = true;
        files.execute(() -> {
            Bitmap still = null;
            CameraMedia.VideoInfo info = null;
            String error = null;
            try {
                CameraMedia.populate(getContentResolver(), source, returned, movie);
                if (movie) info = CameraMedia.videoInfo(source);
                else still = DocumentPdf.readPage(source, 1024);
            } catch (IOException | RuntimeException failure) {
                error = failure.getMessage() == null ? "Çekim açılamadı. Tekrar çekebilirsin." : failure.getMessage();
            }
            Bitmap loaded = still;
            CameraMedia.VideoInfo loadedVideo = info;
            String problem = error;
            main.post(() -> captureLoaded(captureId, loaded, loadedVideo, problem, restore));
        });
    }

    private void captureLoaded(String captureId, Bitmap still, CameraMedia.VideoInfo info, String error, boolean restore) {
        if (isFinishing() || isDestroyed() || !captureId.equals(id)) {
            if (still != null) still.recycle();
            return;
        }
        busy = choosingSaveFile;
        if (error != null) {
            discardCapture();
            notice(error);
            return;
        }
        videoInfo = info;
        duration = info == null ? 0 : info.duration();
        photo = still;
        originalEdits.reset(duration);
        mediaReady = true;
        if (!restore) {
            edits.reset(duration);
            editing = false;
            selected = video ? Tool.TRIM : Tool.CROP;
        }
        showMedia();
        if (video) loadThumbnails(captureId, duration, CameraMedia.source(this, captureId));
    }

    private void loadThumbnails(String sourceId, int duration, File source) {
        previews.execute(() -> {
            List<Bitmap> frames = VideoFrames.load(source, duration, 8);
            main.post(() -> {
                if (isDestroyed() || isFinishing() || !sourceId.equals(id)) return;
                thumbnails = frames;
                if (timeline != null) timeline.thumbnails(frames);
            });
        });
    }

    private MediaEdits displayEdits() { return editing ? edits : originalEdits; }

    private void switchMode(boolean openEditor) {
        if (busy || !mediaReady || editing == openEditor) return;
        releasePreview();
        editing = openEditor;
        previewEffects = true;
        visiblePixels = null;
        showMedia();
    }

    private void showMedia() {
        String title = video ? "Video" : "Fotoğraf";
        LinearLayout root = screen(editing ? (video ? "Videoyu düzenle" : "Fotoğrafı düzenle") : title);
        status = label(choosingSaveFile ? "Kayıt konumu seçiliyor…" : "", 13, MUTED);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        status.setVisibility(choosingSaveFile ? View.VISIBLE : View.GONE);
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));
        preview = new FrameLayout(this);
        preview.setBackgroundColor(BACKDROP);
        LinearLayout.LayoutParams viewSize = new LinearLayout.LayoutParams(-1, 0, 1);
        viewSize.topMargin = viewSize.bottomMargin = dp(9);
        root.addView(preview, viewSize);
        texture = null;
        photoPreview = null;
        captionLayer = null;
        timeline = null;
        trimRange = null;
        play = null;
        panel = null;
        undoButton = redoButton = compare = editButton = null;
        adjustingSlider = scrubbing = false;
        tabs.clear();

        if (video) {
            texture = new TextureView(this);
            preview.addView(texture, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
            texture.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                refreshCaption();
                placeCaptionInput();
            });
            preview.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if (player != null) resizeTexture(player.getVideoSize());
            });
        } else {
            photoPreview = new PhotoPreview(this, displayEdits(), this::checkpoint);
            photoPreview.images(photo, null);
            preview.addView(photoPreview, new FrameLayout.LayoutParams(-1, -1));
        }
        if (editing) {
            preview.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> placeCaptionInput());
            captionLayer = new CaptionLayer(this, edits, video, this::captionFrame,
                    () -> captionInput != null || photoPreview != null && photoPreview.isComparing(),
                    this::beginCaptionMove, this::openCaptionInput);
            captionLayer.position(videoPosition);
            preview.addView(captionLayer, new FrameLayout.LayoutParams(-1, -1));
            showEditorControls(root);
        } else {
            LinearLayout previewActions = new LinearLayout(this);
            previewActions.setGravity(Gravity.CENTER);
            if (video) play = addPill(previewActions, "Oynat", false, this::togglePlay);
            editButton = addPill(previewActions, "Düzenle", true, () -> switchMode(true));
            root.addView(previewActions, new LinearLayout.LayoutParams(-1, -2));
        }
        LinearLayout actions = new LinearLayout(this);
        LinearLayout.LayoutParams actionRow = new LinearLayout.LayoutParams(-1, -2);
        actionRow.topMargin = dp(5);
        save = pill(Build.VERSION.SDK_INT >= 29 ? "Galeriye kaydet" : "Kaydet", false, () -> export(false));
        send = pill("Sohbete gönder", true, () -> export(true));
        LinearLayout.LayoutParams saveBox = new LinearLayout.LayoutParams(0, dp(50), 1);
        saveBox.rightMargin = dp(8);
        actions.addView(save, saveBox);
        actions.addView(send, new LinearLayout.LayoutParams(0, dp(50), 1));
        root.addView(actions, actionRow);
        setContentView(root);
        if (editing) showTool();
        enableActions();
        if (active && video && !busy) startPreview();
        if (!video && editing) renderPhoto();
    }

    private void showEditorControls(LinearLayout root) {
        LinearLayout history = new LinearLayout(this);
        history.setGravity(Gravity.CENTER_VERTICAL);
        if (video) play = addChip(history, "Oynat", true, this::togglePlay);
        undoButton = addChip(history, "Geri al", false, () -> restoreHistory(undo, redo));
        redoButton = addChip(history, "Yinele", false, () -> restoreHistory(redo, undo));
        if (!video) {
            compare = addChip(history, "Orijinali gör", false, () -> {
                PhotoPreview current = photoPreview;
                comparePhoto(true);
                main.postDelayed(() -> {
                    if (photoPreview == current) comparePhoto(false);
                }, 800);
            });
            compare.setOnTouchListener((view, event) -> {
                if (!view.isEnabled()) return false;
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        view.setPressed(true);
                        comparePhoto(true);
                    }
                    case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        view.setPressed(false);
                        comparePhoto(false);
                    }
                    default -> { }
                }
                return true;
            });
        }
        root.addView(history, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout tools = scrollRow(root);
        Tool[] modes = video
                ? new Tool[]{Tool.TRIM, Tool.CAPTION, Tool.FILTER, Tool.CROP, Tool.ROTATE, Tool.SPEED, Tool.AUDIO,
                Tool.LIGHT, Tool.CONTRAST, Tool.SATURATION, Tool.WARMTH, Tool.QUALITY, Tool.RESET}
                : new Tool[]{Tool.CROP, Tool.CAPTION, Tool.FILTER, Tool.STRAIGHTEN, Tool.ROTATE, Tool.LIGHT,
                Tool.CONTRAST, Tool.WARMTH, Tool.SATURATION, Tool.HIGHLIGHTS, Tool.SHADOWS,
                Tool.VIGNETTE, Tool.SHARPEN, Tool.RESET};
        for (Tool tool : modes) {
            Button button = addChip(tools, tool.label, false, () -> select(tool));
            tabs.put(tool, button);
        }
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(0, dp(4), 0, dp(3));
        root.addView(panel, new LinearLayout.LayoutParams(-1, -2));
    }

    private void comparePhoto(boolean original) {
        photoPreview.comparing(original);
        refreshCaption();
    }

    private RectF captionFrame() {
        if (video && texture != null) {
            return new RectF(texture.getLeft(), texture.getTop(), texture.getRight(), texture.getBottom());
        }
        return photoPreview != null ? photoPreview.frameBounds() : new RectF();
    }

    private void refreshCaption() {
        if (captionLayer != null) captionLayer.invalidate();
    }

    private void beginCaptionMove() {
        checkpoint();
        if (player != null) player.pause();
    }

    private void checkpoint() {
        MediaEdits.Snapshot current = edits.snapshot();
        if (!current.equals(undo.peekFirst())) {
            undo.addFirst(current);
            if (undo.size() > 24) undo.removeLast();
        }
        redo.clear();
        updateHistory();
    }

    private void updateHistory() {
        if (undoButton == null) return;
        undoButton.setEnabled(!busy && !undo.isEmpty());
        redoButton.setEnabled(!busy && !redo.isEmpty());
        if (compare != null) compare.setEnabled(!busy);
    }

    private void restoreHistory(Deque<MediaEdits.Snapshot> from, Deque<MediaEdits.Snapshot> to) {
        if (busy) return;
        if (captionInput != null) closeCaptionInput(true);
        MediaEdits.Snapshot current = edits.snapshot();
        MediaEdits.Snapshot change = from.pollFirst();
        while (current.equals(change)) change = from.pollFirst();
        if (change != null) {
            to.addFirst(current);
            edits.restore(change);
            if (player != null) {
                player.setPlaybackSpeed(edits.speed);
                player.setVolume(edits.mute ? 0 : 1);
                if (player.getCurrentPosition() < edits.startMs || player.getCurrentPosition() > edits.endMs) seekTo(edits.startMs);
            }
            showTool();
            applyVisuals();
        }
        updateHistory();
    }

    private void select(Tool tool) {
        if (busy) return;
        if (captionInput != null) closeCaptionInput(true);
        if (tool == Tool.ROTATE) {
            checkpoint();
            edits.panX = edits.panY = 0;
            edits.rotation = (edits.rotation + 90) % 360;
            applyVisuals();
            report("Döndürme  " + edits.rotation + "°");
        } else if (tool == Tool.RESET) {
            checkpoint();
            edits.reset(duration);
            applyVisuals();
            if (player != null) {
                player.seekTo(0);
                player.setPlaybackSpeed(1);
                player.setVolume(1);
            }
            showTool();
            report("Düzenlemeler sıfırlandı");
        } else {
            selected = tool;
            showTool();
            if (tool == Tool.CAPTION) {
                if (edits.caption.isEmpty()) openCaptionInput();
                else seekToCaption();
            }
        }
    }

    private void showTool() {
        for (Map.Entry<Tool, Button> entry : tabs.entrySet()) {
            style(entry.getValue(), entry.getKey() == selected);
        }
        panel.removeAllViews();
        timeline = null;
        trimRange = null;
        if (scrubbing && player != null) player.setSeekParameters(SeekParameters.EXACT);
        scrubbing = false;
        if (photoPreview != null) photoPreview.framing(selected == Tool.CROP || selected == Tool.STRAIGHTEN);
        switch (selected) {
            case TRIM -> showTimeline(false);
            case CROP -> {
                LinearLayout options = scrollRow(panel);
                for (MediaEdits.Frame frame : MediaEdits.Frame.values()) {
                    addChip(options, frame.label, frame == edits.frame, () -> {
                        if (busy) return;
                        checkpoint();
                        edits.frame = frame;
                        applyVisuals();
                        showTool();
                    });
                }
                if (!video) panelLabel("Alanı sürükle veya iki parmakla yakınlaştır.");
            }
            case FILTER -> {
                LinearLayout options = scrollRow(panel);
                for (MediaEdits.Tone tone : MediaEdits.Tone.values()) {
                    addChip(options, tone.label, tone == edits.tone, () -> {
                        if (busy) return;
                        checkpoint();
                        edits.tone = tone;
                        applyVisuals();
                        showTool();
                    });
                }
                if (edits.tone != MediaEdits.Tone.NATURAL) adjust("Yoğunluk", edits.filterStrength, 0, 100,
                        value -> edits.filterStrength = value);
            }
            case LIGHT -> adjust("Işık", edits.brightness, value -> edits.brightness = value);
            case CONTRAST -> adjust("Kontrast", edits.contrast, value -> edits.contrast = value);
            case SATURATION -> adjust("Doygunluk", edits.saturation, value -> edits.saturation = value);
            case WARMTH -> adjust("Sıcaklık", edits.warmth, value -> edits.warmth = value);
            case HIGHLIGHTS -> adjust("Açık tonlar", edits.highlights, value -> edits.highlights = value);
            case SHADOWS -> adjust("Gölgeler", edits.shadows, value -> edits.shadows = value);
            case SHARPEN -> adjust("Keskinlik", edits.sharpen, 0, 100, value -> edits.sharpen = value);
            case VIGNETTE -> adjust("Kenar", edits.vignette, 0, 100, value -> edits.vignette = value);
            case STRAIGHTEN -> adjust("Hizala", edits.straighten, -20, 20, value -> edits.straighten = value);
            case CAPTION -> addCaption();
            case SPEED -> {
                LinearLayout choices = scrollRow(panel);
                for (float speed : new float[]{.5f, 1, 1.5f, 2}) {
                    String label = String.format(Locale.forLanguageTag("tr"), "%s×",
                            speed == (int) speed ? Integer.toString((int) speed) : Float.toString(speed).replace('.', ','));
                    addChip(choices, label, edits.speed == speed, () -> {
                        if (busy) return;
                        checkpoint();
                        edits.speed = speed;
                        if (player != null) player.setPlaybackSpeed(speed);
                        showTool();
                    });
                }
            }
            case AUDIO -> {
                LinearLayout choices = scrollRow(panel);
                addChip(choices, "Orijinal ses", !edits.mute, () -> setMute(false));
                addChip(choices, "Sessiz", edits.mute, () -> setMute(true));
            }
            case QUALITY -> {
                LinearLayout choices = scrollRow(panel);
                addChip(choices, "Orijinal boyut", !edits.compact, () -> setCompact(false));
                addChip(choices, "Küçük dosya", edits.compact, () -> setCompact(true));
            }
            default -> { }
        }
        enablePanel(panel, !busy);
    }

    private void setMute(boolean mute) {
        if (busy) return;
        checkpoint();
        edits.mute = mute;
        if (player != null) player.setVolume(mute ? 0 : 1);
        showTool();
    }

    private void setCompact(boolean compact) {
        if (busy) return;
        checkpoint();
        edits.compact = compact;
        showTool();
    }

    private void addCaption() {
        LinearLayout choices = scrollRow(panel);
        addChip(choices, edits.caption.isEmpty() ? "Yazı ekle" : "Yazıyı değiştir", true, this::openCaptionInput);
        if (edits.caption.isEmpty()) return;
        addChip(choices, "Sil", false, () -> {
            if (captionInput != null) closeCaptionInput(false);
            checkpoint();
            edits.caption = "";
            refreshCaption();
            showTool();
        });
        if (video) showTimeline(true);
    }

    private void openCaptionInput() {
        if (!editing || busy || captionInput != null) return;
        if (player != null) player.pause();
        if (selected != Tool.CAPTION) {
            selected = Tool.CAPTION;
            showTool();
        }
        LinearLayout box = new LinearLayout(this);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(dp(6), dp(3), dp(4), dp(3));
        GradientDrawable shell = new GradientDrawable();
        shell.setCornerRadius(dp(22));
        shell.setColor(0xE6213C34);
        box.setBackground(shell);
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setTextColor(Color.WHITE);
        field.setHintTextColor(MUTED);
        field.setTextSize(16);
        field.setHint("Görüntüye yaz");
        field.setImeOptions(EditorInfo.IME_ACTION_DONE);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(EditCaption.MAX_LENGTH)});
        field.setText(edits.caption);
        field.setSelection(field.length());
        field.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            closeCaptionInput(true);
            return true;
        });
        box.addView(field, new LinearLayout.LayoutParams(0, dp(41), 1));
        Button done = pill("✓", true, () -> closeCaptionInput(true));
        done.setContentDescription("Yazıyı uygula");
        box.addView(done, new LinearLayout.LayoutParams(dp(36), dp(30)));
        FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        layout.leftMargin = layout.rightMargin = dp(12);
        inputOverlay = box;
        captionInput = field;
        preview.addView(box, layout);
        placeCaptionInput();
        captionLayer.setEnabled(false);
        refreshCaption();
        field.requestFocus();
        field.post(() -> {
            InputMethodManager keyboard = getSystemService(InputMethodManager.class);
            if (captionInput == field && keyboard != null) keyboard.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void placeCaptionInput() {
        if (inputOverlay == null || preview.getWidth() == 0) return;
        RectF frame = captionFrame();
        if (frame.width() <= 0 || frame.height() <= 0) return;
        int edge = dp(5);
        int height = dp(47);
        int width = Math.max(1, Math.round(frame.width()) - edge * 2);
        int left = Math.round(frame.left) + edge;
        int top = Math.round(frame.centerY()) - height / 2;
        FrameLayout.LayoutParams current = (FrameLayout.LayoutParams) inputOverlay.getLayoutParams();
        if (width == current.width && left == current.leftMargin && top == current.topMargin) return;
        FrameLayout.LayoutParams layout = new FrameLayout.LayoutParams(width, height, Gravity.TOP | Gravity.LEFT);
        layout.leftMargin = left;
        layout.topMargin = Math.max(0, top);
        inputOverlay.setLayoutParams(layout);
    }

    private void closeCaptionInput(boolean apply) {
        if (captionInput == null) return;
        EditText field = captionInput;
        String value = field.getText().toString().trim();
        if (apply && !value.equals(edits.caption)) {
            checkpoint();
            if (edits.caption.isEmpty()) {
                edits.captionX = CaptionTrack.DEFAULT_X;
                edits.captionY = CaptionTrack.DEFAULT_Y;
                edits.setCaptionRange(new CaptionTrack.Range(edits.startMs, edits.endMs));
            }
            edits.caption = value;
        }
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(field.getWindowToken(), 0);
        preview.removeView(inputOverlay);
        inputOverlay = null;
        captionInput = null;
        captionLayer.setEnabled(!busy);
        refreshCaption();
        showTool();
        if (apply) seekToCaption();
    }

    private void seekToCaption() {
        if (!video || edits.caption.isEmpty()) return;
        int position = player == null ? videoPosition : (int) player.getCurrentPosition();
        CaptionTrack.Range range = edits.captionTrack().editorRange(edits.startMs, edits.endMs);
        if (position < range.startMs() || position >= range.endMs()) {
            if (player != null) player.pause();
            seekTo(range.startMs());
        }
    }

    private void adjust(String title, int current, IntConsumer update) {
        adjust(title, current, -100, 100, update);
    }

    private void adjust(String title, int current, int minimum, int maximum, IntConsumer update) {
        TextView display = panelLabel(title + "  " + current);
        SeekBar slider = new SeekBar(this);
        slider.setContentDescription(title);
        slider.setProgressTintList(ColorStateList.valueOf(MINT));
        slider.setThumbTintList(ColorStateList.valueOf(MINT));
        slider.setMax(maximum - minimum);
        slider.setProgress(current - minimum);
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;
            private boolean changed;
            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (!fromUser || busy) return;
                if (!dragging || !changed) checkpoint();
                changed = true;
                int actual = minimum + value;
                update.accept(actual);
                display.setText(title + "  " + actual);
                applyVisuals();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) {
                dragging = true;
                changed = false;
                adjustingSlider = true;
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                adjustingSlider = false;
                if (video && changed && !busy) {
                    main.removeCallbacks(videoEffects);
                    refreshVideoEffects();
                }
            }
        });
        panel.addView(slider, new LinearLayout.LayoutParams(-1, dp(43)));
    }

    private void showTimeline(boolean caption) {
        trimRange = panelLabel("");
        timeline = new VideoTimeline(this, duration, caption, new VideoTimeline.Listener() {
            @Override public void started(VideoTimeline.Handle handle) {
                if (busy) return;
                scrubbing = true;
                lastScrubSeek = 0;
                if (handle != VideoTimeline.Handle.PLAYHEAD) checkpoint();
                if (player != null) {
                    player.pause();
                    player.setSeekParameters(SeekParameters.CLOSEST_SYNC);
                }
            }

            @Override public void moved(VideoTimeline.Handle handle, int position, boolean finished) {
                if (busy) return;
                int target = position;
                if (caption && handle != VideoTimeline.Handle.PLAYHEAD) {
                    CaptionTrack.Range range = edits.captionTrack().editorRange(edits.startMs, edits.endMs);
                    range = handle == VideoTimeline.Handle.START
                            ? CaptionTrack.changeStart(range, position, edits.startMs)
                            : CaptionTrack.changeEnd(range, position, edits.endMs);
                    edits.setCaptionRange(range);
                    target = handle == VideoTimeline.Handle.START ? range.startMs() : Math.max(range.startMs(), range.endMs() - 1);
                    refreshCaption();
                } else if (handle == VideoTimeline.Handle.START) {
                    edits.trimStart(position);
                    target = edits.startMs;
                } else if (handle == VideoTimeline.Handle.END) {
                    edits.trimEnd(position, duration);
                    target = Math.max(edits.startMs, edits.endMs - 1);
                }
                target = Math.max(0, Math.min(target, duration - 1));
                scrubbing = !finished;
                if (finished && player != null) player.setSeekParameters(SeekParameters.EXACT);
                updateTimeline(target, true);
                if (captionLayer != null) captionLayer.position(target);
                long now = SystemClock.uptimeMillis();
                if (finished || now - lastScrubSeek >= 110) {
                    lastScrubSeek = now;
                    seekTo(target);
                }
            }
        });
        if (caption) timeline.window(edits.startMs, edits.endMs);
        timeline.thumbnails(thumbnails);
        panel.addView(timeline, new LinearLayout.LayoutParams(-1, dp(56)));
        updateTimeline(player == null ? videoPosition : (int) player.getCurrentPosition(), true);
    }

    private void updateTimeline(int cursor, boolean updateLabel) {
        if (timeline == null) return;
        boolean caption = selected == Tool.CAPTION;
        CaptionTrack.Range range = caption ? edits.captionTrack().editorRange(edits.startMs, edits.endMs)
                : new CaptionTrack.Range(edits.startMs, edits.endMs);
        timeline.markers(range.startMs(), range.endMs(), cursor);
        if (!updateLabel) return;
        String text;
        if (caption) {
            boolean outside = edits.captionTrack().exportRange(edits.startMs, edits.endMs).empty();
            text = outside ? "Yazı kesimin dışında. Kolları sürükle."
                    : "Yazı  " + time(Math.round((range.startMs() - edits.startMs) / edits.speed))
                            + " – " + time(Math.round((range.endMs() - edits.startMs) / edits.speed));
        } else {
            text = time(edits.startMs) + " – " + time(edits.endMs)
                    + "    ·    " + time(Math.round((edits.endMs - edits.startMs) / edits.speed));
        }
        if (!text.contentEquals(trimRange.getText())) trimRange.setText(text);
    }

    private static String time(int millis) {
        int seconds = millis / 1000;
        return String.format(Locale.US, "%02d:%02d.%d", seconds / 60, seconds % 60, millis % 1000 / 100);
    }

    private void startPreview() {
        if (player != null || texture == null || !validId() || duration <= 0) return;
        ExoPlayer current = new ExoPlayer.Builder(this).build();
        player = current;
        current.addListener(new Player.Listener() {
            @Override public void onVideoSizeChanged(VideoSize size) { resizeTexture(size); }
            @Override public void onIsPlayingChanged(boolean playing) { play.setText(playing ? "Duraklat" : "Oynat"); }
            @Override public void onPlayerError(PlaybackException error) {
                previewFailed(current);
            }
        });
        try {
            MediaEdits shown = displayEdits();
            current.setVideoTextureView(texture);
            current.setVolume(shown.mute ? 0 : 1);
            current.setPlaybackSpeed(shown.speed);
            previewLook = shown.videoLook();
            if (editing && previewEffects) current.setVideoEffects(VideoEdits.effects(shown, videoInfo, false));
            current.setMediaItem(VideoEdits.preview(CameraMedia.source(this, id)));
            current.seekTo(Math.max(shown.startMs, Math.min(videoPosition, (long) shown.endMs - 1)));
            current.prepare();
            main.postDelayed(videoTick, 50);
        } catch (RuntimeException failure) {
            previewFailed(current);
        }
    }

    private void previewFailed(ExoPlayer failed) {
        if (player != failed) return;
        releasePreview();
        if (editing && previewEffects && !VideoEdits.effects(edits, videoInfo, false).isEmpty()) {
            previewEffects = false;
            report("Efektli önizleme açılamadı. Düzenlemeleri kaydederken uygulamayı deneyeceğiz.");
            if (active && !busy) startPreview();
        } else report("Video önizlemesi açılamadı.");
    }

    private void applyVisuals() {
        refreshCaption();
        if (!video) {
            if (photoPreview != null) photoPreview.invalidate();
            renderPhoto();
            return;
        }
        if (adjustingSlider) return;
        main.removeCallbacks(videoEffects);
        main.postDelayed(videoEffects, 160);
    }

    private void refreshVideoEffects() {
        if (player == null || busy || edits.videoLook().equals(previewLook)) return;
        boolean playing = player.getPlayWhenReady();
        // Set the effects before preparing the frame pipeline, including for a paused video.
        releasePreview();
        previewEffects = true;
        if (active) {
            startPreview();
            if (player != null && playing) player.play();
        }
    }

    private void renderPhoto() {
        if (!editing || photo == null || photoPreview == null) return;
        MediaEdits.Pixels wanted = edits.pixels();
        if (wanted.equals(visiblePixels)) return;
        if (!wanted.changed()) {
            visiblePixels = wanted;
            photoPreview.images(photo, null);
            return;
        }
        if (renderingPhoto) return;
        renderingPhoto = true;
        Bitmap original = photo;
        previews.execute(() -> {
            Bitmap adjusted;
            try {
                adjusted = PhotoEdits.preview(original, wanted);
            } catch (RuntimeException failure) {
                adjusted = null;
            }
            Bitmap result = adjusted;
            main.post(() -> {
                renderingPhoto = false;
                if (!editing || isFinishing() || isDestroyed()) {
                    if (result != null && result != original) result.recycle();
                    return;
                }
                if (!wanted.equals(edits.pixels())) {
                    if (result != null && result != original) result.recycle();
                    renderPhoto();
                    return;
                }
                if (result == null) {
                    report("Renk önizlemesi hazırlanamadı.");
                    return;
                }
                visiblePixels = wanted;
                photoPreview.images(original, result);
            });
        });
    }

    private void seekTo(int position) {
        videoPosition = position;
        if (captionLayer != null) captionLayer.position(position);
        if (player != null) player.seekTo(position);
    }

    private void togglePlay() {
        if (busy) return;
        if (player == null) startPreview();
        if (player == null) return;
        if (player.isPlaying()) player.pause();
        else {
            player.setSeekParameters(SeekParameters.EXACT);
            MediaEdits shown = displayEdits();
            long position = player.getCurrentPosition();
            if (position < shown.startMs || position >= shown.endMs - 100) player.seekTo(shown.startMs);
            player.play();
        }
    }

    private void pollVideo() {
        if (player == null) return;
        MediaEdits shown = displayEdits();
        if (player.isPlaying() && player.getCurrentPosition() >= shown.endMs) {
            player.pause();
            player.seekTo(shown.startMs);
        }
        int position = (int) player.getCurrentPosition();
        if (!scrubbing) {
            updateTimeline(position, false);
            if (captionLayer != null) captionLayer.position(position);
        }
        main.postDelayed(videoTick, 45);
    }

    private void resizeTexture(VideoSize size) {
        if (preview == null || texture == null || size.width <= 0 || size.height <= 0) return;
        if (preview.getWidth() == 0 || preview.getHeight() == 0) return;
        float aspect = size.width * size.pixelWidthHeightRatio / size.height;
        if (editing && previewEffects && videoInfo != null && (edits.rotation != 0 || edits.frame.aspect > 0)) {
            MediaEdits.Crop dimensions = MediaEdits.crop(videoInfo.width(), videoInfo.height(), edits.rotation, edits.frame);
            aspect = (float) dimensions.width() / dimensions.height();
        }
        int width = Math.min(preview.getWidth(), Math.max(1, Math.round(preview.getHeight() * aspect)));
        int height = Math.max(1, Math.round(width / aspect));
        if (texture.getLayoutParams().width != width || texture.getLayoutParams().height != height) {
            texture.setLayoutParams(new FrameLayout.LayoutParams(width, height, Gravity.CENTER));
        }
    }

    private void releasePreview() {
        main.removeCallbacks(videoTick);
        main.removeCallbacks(videoEffects);
        if (player == null) return;
        videoPosition = (int) Math.min(Integer.MAX_VALUE, player.getCurrentPosition());
        ExoPlayer old = player;
        player = null;
        old.release();
        play.setText("Oynat");
    }

    private void export(boolean deliver) {
        if (busy || choosingSaveFile || !validId()) return;
        if (captionInput != null) closeCaptionInput(true);
        MediaEdits chosen = new MediaEdits();
        MediaEdits.Snapshot settings = displayEdits().snapshot();
        chosen.restore(settings);
        File original = CameraMedia.source(this, id);
        File output = CameraMedia.edited(this, id, video);
        if (output.isFile() && output.length() > 0 && settings.equals(cachedExport)
                && (video || !deliver || output.length() <= ChatContent.FILE_LIMIT)) {
            finishedExport(output, deliver, settings);
            return;
        }
        cachedExport = null;
        if (output.exists() && !output.delete()) {
            notice("Önceki taslak temizlenemedi. Tekrar dene.");
            return;
        }
        setBusy(true, video ? "Video hazırlanıyor…" : "Fotoğraf hazırlanıyor…");
        boolean copyVideo = video && videoInfo.mp4() && settings.equals(originalEdits.snapshot());
        if (video && !copyVideo) exportVideo(original, output, deliver, chosen, settings);
        else files.execute(() -> {
            try {
                if (copyVideo) Files.copy(original.toPath(), output.toPath());
                else PhotoEdits.save(original, output, chosen, deliver);
                main.post(() -> finishedExport(output, deliver, settings));
            } catch (IOException | RuntimeException failure) {
                String reason = failure instanceof IOException && failure.getMessage() != null
                        ? failure.getMessage() : "Dosya hazırlanamadı.";
                main.post(() -> failedExport(output, reason));
            }
        });
    }

    private void exportVideo(File source, File output, boolean deliver, MediaEdits chosen, MediaEdits.Snapshot settings) {
        releasePreview();
        try {
            exporter = VideoEdits.create(this, chosen.compact, new Transformer.Listener() {
                @Override public void onCompleted(Composition composition, ExportResult result) {
                    exporter = null;
                    main.removeCallbacks(exportTick);
                    finishedExport(output, deliver, settings);
                }
                @Override public void onError(Composition composition, ExportResult result, ExportException failure) {
                    exporter = null;
                    main.removeCallbacks(exportTick);
                    failedExport(output, "Video hazırlanamadı. Kalite bölümünden Küçük dosya seçip tekrar deneyebilirsin.");
                }
            });
            exporter.start(VideoEdits.export(source, chosen, videoInfo), output.getPath());
            main.postDelayed(exportTick, 250);
        } catch (RuntimeException failure) {
            if (exporter != null) exporter.cancel();
            exporter = null;
            failedExport(output, "Video düzenleme başlatılamadı.");
        }
    }

    private void pollExport() {
        if (exporter == null) return;
        if (exporter.getProgress(progress) == Transformer.PROGRESS_STATE_AVAILABLE) {
            report("Video hazırlanıyor… %" + progress.progress);
        }
        main.postDelayed(exportTick, 250);
    }

    private void finishedExport(File output, boolean deliver, MediaEdits.Snapshot settings) {
        if (isDestroyed() || isFinishing()) return;
        if (!output.isFile() || output.length() <= 0) {
            failedExport(output, "Düzenlenen dosya oluşturulamadı.");
            return;
        }
        cachedExport = settings;
        if (deliver) {
            if (output.length() > ChatContent.FILE_LIMIT && (!video || !allowLargeVideo)) {
                setBusy(false, "");
                notice("Bu sohbet yolunda sınır 8 MB. Videoyu kısaltabilir, Kalite bölümünden Küçük dosya seçebilir veya galeriye kaydedebilirsin.");
                return;
            }
            handedOff = true;
            setResult(RESULT_OK, new Intent().putExtra(CameraMedia.ID, id).putExtra(CameraMedia.VIDEO, video));
            finish();
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            copyFinished(output, null);
        } else {
            try {
                choosingSaveFile = true;
                Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType(CameraMedia.mime(video)).putExtra(Intent.EXTRA_TITLE, CameraMedia.name(video));
                startActivityForResult(save, SAVE_FILE);
            } catch (ActivityNotFoundException failure) {
                choosingSaveFile = false;
                failedExport(output, "Dosya kaydetme ekranı açılamadı.");
            }
        }
    }

    private void copyFinished(File output, Uri destination) {
        setBusy(true, "Kaydediliyor…");
        files.execute(() -> {
            try {
                if (destination == null) CameraMedia.saveToGallery(getContentResolver(), output, video);
                else CameraMedia.copyTo(getContentResolver(), output, destination);
                main.post(() -> setBusy(false, destination == null ? "Galeriye kaydedildi" : "Dosya kaydedildi"));
            } catch (IOException | RuntimeException failure) {
                main.post(() -> failedExport(output, "Düzenlenen dosya kaydedilemedi."));
            }
        });
    }

    private void failedExport(File output, String reason) {
        cachedExport = null;
        output.delete();
        if (isDestroyed() || isFinishing()) return;
        setBusy(false, "");
        notice(reason);
    }

    private void setBusy(boolean value, String message) {
        if (isDestroyed() || isFinishing()) return;
        busy = value;
        report(message);
        enableActions();
        if (!busy && active && video) startPreview();
    }

    private void enableActions() {
        if (save == null || send == null) return;
        save.setEnabled(!busy);
        send.setEnabled(!busy);
        if (play != null) play.setEnabled(!busy);
        if (editButton != null) editButton.setEnabled(!busy);
        for (Button button : tabs.values()) button.setEnabled(!busy);
        if (panel != null) enablePanel(panel, !busy);
        if (photoPreview != null) photoPreview.setEnabled(!busy);
        if (captionLayer != null) captionLayer.setEnabled(!busy && captionInput == null);
        updateHistory();
    }

    private static void enablePanel(View view, boolean enabled) {
        view.setEnabled(enabled);
        if (view instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) enablePanel(group.getChildAt(i), enabled);
        }
    }

    private void report(String message) {
        if (status == null) return;
        status.setText(message);
        status.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override public void onBackPressed() {
        if (!busy) {
            if (mediaReady && editing) {
                if (captionInput != null) closeCaptionInput(true);
                switchMode(false);
            } else super.onBackPressed();
        } else if (exporter != null) {
            new AlertDialog.Builder(this).setTitle("Video hazırlığı durdurulsun mu?")
                    .setNegativeButton("Devam et", null)
                    .setPositiveButton("Durdur", (d, which) -> {
                        if (exporter == null) return;
                        exporter.cancel();
                        exporter = null;
                        main.removeCallbacks(exportTick);
                        CameraMedia.edited(this, id, video).delete();
                        setBusy(false, "Hazırlık durduruldu");
                    }).show();
        }
    }

    @Override protected void onDestroy() {
        releasePreview();
        main.removeCallbacks(exportTick);
        if (exporter != null) exporter.cancel();
        if (photoPreview != null) photoPreview.images(null, null);
        photo = null;
        previews.shutdownNow();
        if (validId() && isFinishing()) {
            File original = CameraMedia.source(this, id);
            File edited = CameraMedia.edited(this, id, video);
            boolean keep = handedOff;
            files.execute(() -> {
                original.delete();
                if (!keep) edited.delete();
            });
        }
        files.shutdown();
        super.onDestroy();
    }

    private boolean validId() { return id != null && ChatContent.uuid(id); }

    private void discardCapture() {
        if (validId()) CameraMedia.source(this, id).delete();
        id = null;
    }

    private void notice(String message) {
        if (!isFinishing() && !isDestroyed()) {
            new AlertDialog.Builder(this).setMessage(message).setPositiveButton("Tamam", null).show();
        }
    }

    private LinearLayout screen(String title) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(8), dp(12), dp(10));
        root.setBackgroundColor(INK);
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = label(title, 20, Color.WHITE);
        heading.setTypeface(null, Typeface.BOLD);
        header.addView(heading, new LinearLayout.LayoutParams(0, dp(50), 1));
        header.addView(pill(editing && mediaReady ? "Geri" : "Kapat", false, this::onBackPressed), new LinearLayout.LayoutParams(-2, dp(43)));
        root.addView(header);
        return root;
    }

    private LinearLayout scrollRow(LinearLayout parent) {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(row, new FrameLayout.LayoutParams(-2, -2));
        parent.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private TextView panelLabel(String text) {
        TextView view = label(text, 13, MUTED);
        panel.addView(view, new LinearLayout.LayoutParams(-1, dp(22)));
        return view;
    }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private Button addPill(LinearLayout row, String text, boolean highlighted, Runnable action) {
        Button button = pill(text, highlighted, action);
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(-2, dp(46));
        box.rightMargin = dp(6);
        row.addView(button, box);
        return button;
    }

    private Button addChip(LinearLayout row, String text, boolean highlighted, Runnable action) {
        Button button = pill(text, highlighted, action);
        button.setTextSize(11);
        button.setPadding(dp(6), 0, dp(6), 0);
        button.setIncludeFontPadding(false);
        button.setMinimumWidth(0);
        button.setMinimumHeight(0);
        LinearLayout.LayoutParams box = new LinearLayout.LayoutParams(-2, dp(24));
        box.rightMargin = dp(4);
        box.bottomMargin = dp(3);
        row.addView(button, box);
        return button;
    }

    private Button pill(String text, boolean highlighted, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(14);
        button.setGravity(Gravity.CENTER);
        button.setMinWidth(0);
        button.setMinHeight(0);
        button.setPadding(dp(12), 0, dp(12), 0);
        button.setStateListAnimator(null);
        style(button, highlighted);
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private void style(Button button, boolean highlighted) {
        GradientDrawable oval = new GradientDrawable();
        oval.setCornerRadius(dp(999));
        oval.setColor(highlighted ? MINT : 0xFF28443D);
        int color = highlighted ? 0xFF102820 : Color.WHITE;
        button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{0xFF829991, color}));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x467BEAD0), oval, null));
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
