package com.closecells.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.ImageFormat;
import android.hardware.Camera;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.OrientationEventListener;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.closecells.app.DocumentScanControl.Icon;

@SuppressWarnings("deprecation")
public final class DocumentScanActivity extends Activity {
    static final String SCAN_ID = "document-scan-id";
    private static final int CAMERA_PERMISSION = 1;
    private static final int MAX_PAGES = 10;
    private static final int INK = 0xFF102D28;
    private static final long FRAME_INTERVAL_MS = 180;
    private static final long GUIDE_MAX_AGE_MS = 400;
    private static final long JPEG_TIMEOUT_MS = 6000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService analyzer = Executors.newSingleThreadExecutor();
    private final DocumentCorners.Stability stability = new DocumentCorners.Stability();
    private final Runnable jpegTimeout = this::captureFailed;
    private final Camera.CameraInfo cameraInfo = new Camera.CameraInfo();
    private String id;
    private File session;
    private int pages;
    private boolean reviewing;
    private boolean readyToFinish;
    private boolean busy;
    private boolean waitingForJpeg;
    private boolean resumed;
    private boolean automatic = true;
    private boolean analyzing;
    private long lastAnalyzed;
    private long lastDetected;
    private DocumentCorners.Quad visibleCorners;
    private float previewAspect;
    private int orientation;
    private Camera camera;
    private Camera.Size previewSize;
    private OrientationEventListener orientationListener;
    private FrameLayout viewport;
    private SurfaceView surface;
    private DocumentScanGuide guide;
    private ImageView review;
    private Bitmap reviewBitmap;
    private TextView status;
    private DocumentScanControl cancel;
    private DocumentScanControl mode;
    private DocumentScanControl capture;
    private DocumentScanControl next;
    private DocumentScanControl remove;
    private DocumentScanControl send;

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        id = saved == null ? UUID.randomUUID().toString() : saved.getString(SCAN_ID);
        pages = saved == null ? 0 : saved.getInt("pages");
        reviewing = saved != null && saved.getBoolean("review");
        automatic = saved == null || saved.getBoolean("automatic", true);
        File root = new File(getCacheDir(), "document-scans");
        session = new File(root, id);
        if (!session.mkdirs() && !session.isDirectory()) {
            new AlertDialog.Builder(this).setMessage("Tarama alanı oluşturulamadı. Telefonun depolama alanını kontrol et.")
                    .setPositiveButton("Kapat", (d, w) -> finish()).setOnCancelListener(d -> finish()).show();
            return;
        }
        expireOldScans(root);
        getWindow().setStatusBarColor(INK);
        getWindow().setNavigationBarColor(INK);
        getWindow().getDecorView().setSystemUiVisibility(0);
        buildScreen();
        orientationListener = new OrientationEventListener(this) {
            @Override public void onOrientationChanged(int degrees) {
                if (degrees != ORIENTATION_UNKNOWN) orientation = ((degrees + 45) / 90 * 90) % 360;
            }
        };
        if (reviewing) showReview();
        else updateControls();
    }

    private void buildScreen() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(INK);
        layout.setPadding(dp(16), dp(6), dp(16), dp(10));
        TextView title = label("Belge tarama", 22);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        layout.addView(title, new LinearLayout.LayoutParams(-1, dp(44)));
        status = label("", 14);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        layout.addView(status, new LinearLayout.LayoutParams(-1, -2));

        viewport = new FrameLayout(this);
        viewport.setBackgroundColor(0xFF0A2A24);
        viewport.setClipChildren(true);
        LinearLayout.LayoutParams preview = new LinearLayout.LayoutParams(-1, 0, 1);
        preview.topMargin = dp(12);
        preview.bottomMargin = dp(12);
        layout.addView(viewport, preview);
        surface = new SurfaceView(this);
        viewport.addView(surface, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        guide = new DocumentScanGuide(this, surface);
        viewport.addView(guide, new FrameLayout.LayoutParams(-1, -1));
        review = new ImageView(this);
        review.setScaleType(ImageView.ScaleType.FIT_CENTER);
        review.setContentDescription("Belge sayfası önizlemesi");
        viewport.addView(review, new FrameLayout.LayoutParams(-1, -1));
        viewport.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> resizePreview());
        surface.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder holder) { startCamera(); }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {}
            @Override public void surfaceDestroyed(SurfaceHolder holder) { releaseCamera(); }
        });

        LinearLayout controls = new LinearLayout(this);
        controls.setGravity(Gravity.CENTER);
        cancel = addControl(controls, Icon.CLOSE, "Vazgeç", this::cancelScan);
        mode = addControl(controls, Icon.AUTO, "Otomatik", this::toggleMode);
        capture = addControl(controls, Icon.CAPTURE, "Çek", this::captureOrStart);
        remove = addControl(controls, Icon.DELETE, "Sayfayı sil", this::removePage);
        next = addControl(controls, Icon.ADD, "Yeni sayfa", this::nextPage);
        send = addControl(controls, Icon.SEND, "PDF gönder", this::preparePdf);
        layout.addView(controls, new LinearLayout.LayoutParams(-1, -2));
        setContentView(layout);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (surface == null) return;
        orientationListener.enable();
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.CAMERA}, CAMERA_PERMISSION);
        } else {
            startCamera();
        }
    }

    @Override protected void onPause() {
        resumed = false;
        if (orientationListener != null) orientationListener.disable();
        main.removeCallbacks(jpegTimeout);
        if (waitingForJpeg) {
            waitingForJpeg = false;
            busy = false;
            updateControls();
        }
        releaseCamera();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putString(SCAN_ID, id);
        state.putInt("pages", pages);
        state.putBoolean("review", reviewing);
        state.putBoolean("automatic", automatic);
        super.onSaveInstanceState(state);
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != CAMERA_PERMISSION) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) startCamera();
        else {
            new AlertDialog.Builder(this).setTitle("Kamera izni gerekli")
                    .setMessage("Belge taramak için CloseCells’e kamera izni ver.")
                    .setPositiveButton("Kapat", (d, w) -> finish()).setOnCancelListener(d -> finish()).show();
        }
    }

    private void startCamera() {
        if (!resumed || reviewing || busy || camera != null || isFinishing()
                || !surface.getHolder().getSurface().isValid()
                || checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return;
        try {
            int rear = findRearCamera();
            if (rear < 0) {
                status.setText("Bu telefonda arka kamera bulunamadı.");
                return;
            }
            camera = Camera.open(rear);
            Camera.Parameters parameters = camera.getParameters();
            Camera.Size picture = pictureSize(parameters.getSupportedPictureSizes());
            if (picture != null) parameters.setPictureSize(picture.width, picture.height);
            previewSize = matchingPreview(parameters.getSupportedPreviewSizes(), parameters.getPictureSize());
            parameters.setPreviewSize(previewSize.width, previewSize.height);
            parameters.setPreviewFormat(ImageFormat.NV21);
            parameters.setRotation(0);
            previewAspect = (float) previewSize.width / previewSize.height;
            List<String> focus = parameters.getSupportedFocusModes();
            if (focus != null && focus.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                parameters.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            }
            camera.setParameters(parameters);
            camera.setDisplayOrientation(cameraInfo.orientation);
            resizePreview();
            camera.setPreviewDisplay(surface.getHolder());
            camera.setPreviewCallbackWithBuffer(this::previewFrame);
            int bufferSize = previewSize.width * previewSize.height * ImageFormat.getBitsPerPixel(ImageFormat.NV21) / 8;
            camera.addCallbackBuffer(new byte[bufferSize]);
            camera.addCallbackBuffer(new byte[bufferSize]);
            camera.startPreview();
            updateControls();
        } catch (IOException | RuntimeException failure) {
            releaseCamera();
            updateControls();
            status.setText("Arka kamera açılamadı. Kamerayı kullanan ekranı kapatıp tekrar dene.");
        }
    }

    private int findRearCamera() {
        for (int index = 0; index < Camera.getNumberOfCameras(); index++) {
            Camera.getCameraInfo(index, cameraInfo);
            if (cameraInfo.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return index;
        }
        return -1;
    }

    private static Camera.Size pictureSize(List<Camera.Size> sizes) {
        Camera.Size chosen = null;
        for (Camera.Size size : sizes) {
            if (size.width > 3264) continue;
            if (chosen == null || size.width * size.height > chosen.width * chosen.height) chosen = size;
        }
        return chosen;
    }

    private static Camera.Size matchingPreview(List<Camera.Size> sizes, Camera.Size picture) {
        Camera.Size chosen = sizes.get(0);
        double best = Double.MAX_VALUE;
        double ratio = (double) picture.width / picture.height;
        for (Camera.Size size : sizes) {
            double score = Math.abs((double) size.width / size.height - ratio)
                    + Math.abs(size.width - 1280) / 20_000.0;
            if (score < best) {
                best = score;
                chosen = size;
            }
        }
        return chosen;
    }

    private void resizePreview() {
        if (previewSize == null || viewport.getWidth() == 0 || viewport.getHeight() == 0) return;
        boolean rotated = cameraInfo.orientation % 180 != 0;
        int sourceWidth = rotated ? previewSize.height : previewSize.width;
        int sourceHeight = rotated ? previewSize.width : previewSize.height;
        float scale = Math.min((float) viewport.getWidth() / sourceWidth, (float) viewport.getHeight() / sourceHeight);
        int width = Math.round(sourceWidth * scale);
        int height = Math.round(sourceHeight * scale);
        if (surface.getLayoutParams().width != width || surface.getLayoutParams().height != height) {
            surface.setLayoutParams(new FrameLayout.LayoutParams(width, height, Gravity.CENTER));
        }
    }

    private void previewFrame(byte[] bytes, Camera current) {
        if (current != camera || bytes == null) return;
        try {
            long now = SystemClock.uptimeMillis();
            if (!resumed || busy || analyzing || now - lastAnalyzed < FRAME_INTERVAL_MS) return;
            int width = previewSize.width;
            int height = previewSize.height;
            if (bytes.length < width * height) return;
            int longest = Math.max(width, height);
            int smallWidth = DocumentScanImage.analysisSize(width, longest);
            int smallHeight = DocumentScanImage.analysisSize(height, longest);
            byte[] luma = DocumentScanImage.samplePreview(bytes, width, height, smallWidth, smallHeight);
            analyzing = true;
            lastAnalyzed = now;
            analyzer.execute(() -> {
                DocumentCorners.Quad corners = DocumentCorners.detect(luma, smallWidth, smallHeight);
                main.post(() -> applyDetection(current, corners, now));
            });
        } finally {
            current.addCallbackBuffer(bytes);
        }
    }

    private void applyDetection(Camera current, DocumentCorners.Quad corners, long frameTime) {
        analyzing = false;
        if (current != camera || !resumed || busy || reviewing || isFinishing()) return;
        if (SystemClock.uptimeMillis() - frameTime > GUIDE_MAX_AGE_MS) {
            clearDetection();
            setStatus(scanHint());
            return;
        }
        visibleCorners = corners;
        lastDetected = frameTime;
        boolean steady = stability.observe(corners, frameTime);
        guide.show(corners, cameraInfo.orientation, steady);
        if (corners == null) {
            setStatus(scanHint());
        } else if (automatic) {
            setStatus("Belge bulundu. Telefonu sabit tut.");
            if (steady) captureOrStart();
        } else {
            setStatus("Belge bulundu. Çek düğmesine dokun.");
        }
    }

    private void clearDetection() {
        visibleCorners = null;
        lastDetected = 0;
        stability.reset();
        guide.show(null, 0, false);
    }

    private void toggleMode() {
        automatic = !automatic;
        stability.reset();
        updateControls();
    }

    private void releaseCamera() {
        if (camera == null) return;
        Camera current = camera;
        camera = null;
        current.setPreviewCallbackWithBuffer(null);
        current.release();
        clearDetection();
    }

    private void captureOrStart() {
        if (busy || pages >= MAX_PAGES) return;
        if (camera == null) {
            startCamera();
            return;
        }
        long age = SystemClock.uptimeMillis() - lastDetected;
        DocumentCorners.Quad corners = age <= GUIDE_MAX_AGE_MS ? visibleCorners : null;
        float aspect = previewAspect;
        int rotation = (cameraInfo.orientation + orientation) % 360;
        busy = true;
        updateControls();
        setStatus("Taranıyor… Telefonu sabit tut.");
        try {
            waitingForJpeg = true;
            main.postDelayed(jpegTimeout, JPEG_TIMEOUT_MS);
            camera.takePicture(null, null, (bytes, current) -> {
                if (current != camera || !waitingForJpeg || isFinishing() || isDestroyed()) return;
                waitingForJpeg = false;
                main.removeCallbacks(jpegTimeout);
                File target = page(pages);
                worker.execute(() -> savePage(target, bytes, corners, aspect, rotation));
            });
        } catch (RuntimeException error) {
            captureFailed();
        }
    }

    private void captureFailed() {
        main.removeCallbacks(jpegTimeout);
        waitingForJpeg = false;
        busy = false;
        releaseCamera();
        // Recovery starts in manual mode to avoid repeatedly taking a failing photo.
        automatic = false;
        updateControls();
        startCamera();
        notice("Sayfa çekilemedi. Tekrar dene.");
    }

    private void savePage(File target, byte[] bytes, DocumentCorners.Quad corners, float aspect, int rotation) {
        Bitmap image = null;
        try {
            DocumentScanImage.save(target, bytes, corners, aspect, rotation);
            image = DocumentPdf.readPage(target, 960);
        } catch (IOException | RuntimeException error) {
            target.delete();
        }
        Bitmap preview = image;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                if (preview != null) preview.recycle();
                return;
            }
            busy = false;
            releaseCamera();
            if (preview == null) {
                automatic = false;
                startCamera();
                updateControls();
                notice("Sayfa kaydedilemedi. Depolama alanını kontrol et ve tekrar dene.");
                return;
            }
            pages++;
            reviewing = true;
            displayReview(preview);
            updateControls();
        });
    }

    private void showReview() {
        updateControls();
        if (pages == 0) return;
        File file = page(pages - 1);
        worker.execute(() -> {
            try {
                Bitmap bitmap = DocumentPdf.readPage(file, 960);
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed() && reviewing && file.equals(page(pages - 1))) {
                        displayReview(bitmap);
                    } else {
                        bitmap.recycle();
                    }
                });
            } catch (IOException | RuntimeException failure) {
                runOnUiThread(() -> notice("Sayfa önizlemesi açılamadı."));
            }
        });
    }

    private void displayReview(Bitmap bitmap) {
        review.setImageBitmap(bitmap);
        if (reviewBitmap != null && reviewBitmap != bitmap) reviewBitmap.recycle();
        reviewBitmap = bitmap;
    }

    private void nextPage() {
        if (busy || pages >= MAX_PAGES) return;
        reviewing = false;
        displayReview(null);
        updateControls();
        startCamera();
    }

    private void removePage() {
        if (busy || pages == 0) return;
        page(--pages).delete();
        if (pages == 0) nextPage();
        else showReview();
    }

    private File page(int index) { return new File(session, "page-" + index + ".jpg"); }

    private void preparePdf() {
        if (busy || pages == 0) return;
        busy = true;
        releaseCamera();
        updateControls();
        status.setText("PDF hazırlanıyor…");
        List<File> collected = new ArrayList<>();
        for (int index = 0; index < pages; index++) collected.add(page(index));
        File output = output(this, id);
        worker.execute(() -> {
            try {
                DocumentPdf.write(collected, output);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    readyToFinish = true;
                    setResult(RESULT_OK, new Intent().putExtra(SCAN_ID, id));
                    finish();
                });
            } catch (IOException | RuntimeException failure) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    busy = false;
                    updateControls();
                    if (!reviewing) startCamera();
                    notice(failure instanceof IOException && failure.getMessage() != null
                            ? failure.getMessage() : "PDF hazırlanamadı. Tekrar dene.");
                });
            }
        });
    }

    static File output(Context context, String id) {
        if (!ChatContent.uuid(id)) throw new IllegalArgumentException("Geçersiz tarama kimliği.");
        return new File(new File(context.getCacheDir(), "document-scans"), id + ".pdf");
    }

    private void updateControls() {
        surface.setVisibility(reviewing ? View.INVISIBLE : View.VISIBLE);
        guide.setVisibility(reviewing ? View.GONE : View.VISIBLE);
        review.setVisibility(reviewing ? View.VISIBLE : View.GONE);
        mode.setVisibility(reviewing ? View.GONE : View.VISIBLE);
        capture.setVisibility(reviewing ? View.GONE : View.VISIBLE);
        capture.describe(camera == null ? "Kamerayı aç" : "Çek");
        mode.icon(automatic ? Icon.AUTO : Icon.MANUAL);
        mode.describe(automatic ? "Otomatik" : "Manuel");
        cancel.setEnabled(!busy);
        mode.setEnabled(!busy);
        capture.setEnabled(!busy && pages < MAX_PAGES);
        next.setVisibility(reviewing && pages < MAX_PAGES ? View.VISIBLE : View.GONE);
        remove.setVisibility(reviewing ? View.VISIBLE : View.GONE);
        next.setEnabled(!busy);
        remove.setEnabled(!busy);
        send.setEnabled(!busy && pages > 0);
        setStatus(reviewing ? pages + " sayfa hazır" : scanHint());
    }

    private String scanHint() {
        return automatic ? "Belgenin dört köşesini kadraja al." : "Belgeyi kadraja al ve Çek düğmesine dokun.";
    }

    private void setStatus(String text) {
        if (!text.contentEquals(status.getText())) status.setText(text);
    }

    @Override public void onBackPressed() { cancelScan(); }

    private void cancelScan() {
        if (busy) return;
        if (pages == 0) {
            finish();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Taramadan vazgeç?")
                .setMessage("Bu taramadaki sayfalar silinecek.")
                .setPositiveButton("Vazgeç", (d, w) -> finish()).setNegativeButton("Taramaya dön", null).show();
    }

    @Override protected void onDestroy() {
        main.removeCallbacks(jpegTimeout);
        if (review != null) displayReview(null);
        analyzer.shutdown();
        if (isFinishing() && session != null) {
            boolean preserveOutput = readyToFinish;
            worker.execute(() -> {
                deleteSession(session);
                if (!preserveOutput) output(this, id).delete();
            });
        }
        worker.shutdown();
        super.onDestroy();
    }

    private void expireOldScans(File root) {
        worker.execute(() -> {
            File[] files = root.listFiles();
            if (files == null) return;
            long cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L;
            for (File file : files) {
                if (!file.equals(session) && file.lastModified() < cutoff) {
                    if (file.isDirectory()) deleteSession(file);
                    else file.delete();
                }
            }
        });
    }

    private static void deleteSession(File directory) {
        File[] pages = directory.listFiles();
        if (pages != null) for (File page : pages) page.delete();
        directory.delete();
    }

    private TextView label(String text, int size) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(Color.WHITE);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private DocumentScanControl addControl(LinearLayout row, Icon icon, String text, Runnable action) {
        DocumentScanControl control = new DocumentScanControl(this, icon, text, action);
        row.addView(control, new LinearLayout.LayoutParams(0, -2, 1));
        return control;
    }

    private void notice(String text) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this).setMessage(text).setPositiveButton("Tamam", null).show();
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
