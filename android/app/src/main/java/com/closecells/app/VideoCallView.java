package com.closecells.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.Chronometer;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.webrtc.RendererCommon;
import org.webrtc.SurfaceViewRenderer;
import org.webrtc.VideoSink;

import java.util.Locale;

final class VideoCallView extends FrameLayout {
    private static final Locale TURKISH = Locale.forLanguageTag("tr-TR");

    private final SurfaceViewRenderer fullVideo;
    private final VideoPreview previewVideo;
    interface Sinks { void accept(VideoSink local, VideoSink remoteCamera, VideoSink display); }
    private final Sinks videoSinks;
    private final Calls.Call call;
    private final CallCamera camera;
    private final CallAudioOutput audio;
    private final LinearLayout top;
    private final TextView name;
    private final TextView status;
    private final Chronometer duration;
    private final TextView route;
    private final TextView lens;
    private final CallControls controls;
    private final LinearLayout previewColumn;
    private final FrameLayout preview;
    private final Button hideCamera;
    private final Button showCamera;
    private VideoSink cameraPreview;
    private final LinearLayout zoomControls;
    private final TextView zoomValue;
    private final Button zoomOut;
    private final Button zoomIn;
    private boolean localFullscreen;
    private boolean remoteScreen;
    private boolean pictureInPicture;
    private boolean controlsHidden;
    private float previewX = Float.NaN;
    private float previewY;

    VideoCallView(Context context, Calls.Call call, Runnable mute, Runnable hangUp, Sinks videoSinks) {
        super(context);
        this.call = call;
        CallMedia media = call.media;
        setBackgroundColor(Color.BLACK);
        camera = media.camera();
        audio = media.audioOutput();
        this.videoSinks = videoSinks;
        fullVideo = renderer();
        previewVideo = new VideoPreview(context);
        fullVideo.init(media.eglContext(), null);
        try {
            previewVideo.init(media.eglContext());
        } catch (RuntimeException | LinkageError failure) {
            fullVideo.release();
            throw failure;
        }
        addView(fullVideo, new LayoutParams(-1, -1));

        top = new LinearLayout(context);
        top.setGravity(Gravity.TOP);
        top.setPadding(dp(14), dp(16), dp(14), dp(24));
        top.setMinimumHeight(dp(164));
        top.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xB8001014, 0x00001014}));
        addView(top, new LayoutParams(-1, -2, Gravity.TOP));

        LinearLayout details = column();
        details.setPaddingRelative(0, dp(4), dp(138), 0);
        top.addView(details, new LinearLayout.LayoutParams(0, -2, 1));
        name = label("", 22);
        name.setTypeface(null, Typeface.BOLD);
        name.setMaxLines(2);
        name.setEllipsize(TextUtils.TruncateAt.END);
        details.addView(name);
        status = label("", 14);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        details.addView(status);
        duration = new Chronometer(context);
        duration.setTextColor(Color.WHITE);
        duration.setTextSize(14);
        details.addView(duration);
        route = label("", 12);
        route.setPadding(0, dp(5), 0, 0);
        details.addView(route);

        previewColumn = column();
        LayoutParams previewPosition = new LayoutParams(dp(126), -2, Gravity.TOP | Gravity.RIGHT);
        previewPosition.topMargin = dp(16);
        previewPosition.rightMargin = dp(14);
        addView(previewColumn, previewPosition);
        preview = new FrameLayout(context);
        preview.setBackground(CallControls.surface(context, 0xD913252A, 16));
        preview.setClipToOutline(true);
        preview.addView(previewVideo, new LayoutParams(-1, -1));
        preview.setContentDescription("Küçük görüntü paneli. Yer değiştirmek için iki kez dokun.");
        preview.setOnClickListener(view -> swapVideo());
        preview.setOnTouchListener(new PreviewTouch());
        lens = label("", 12);
        lens.setGravity(Gravity.CENTER);
        lens.setBackgroundColor(0xB313252A);
        preview.addView(lens, new LayoutParams(-1, dp(25), Gravity.BOTTOM));
        previewColumn.addView(preview, new LinearLayout.LayoutParams(-1, dp(224)));
        hideCamera = previewAction("×", "Paylaşanın kamerasını gizle", true);
        preview.addView(hideCamera, new LayoutParams(dp(44), dp(44), Gravity.TOP | Gravity.RIGHT));
        showCamera = previewAction("Kamerayı göster", "Paylaşanın kamerasını göster", false);
        LayoutParams restore = new LayoutParams(dp(126), dp(48), Gravity.TOP | Gravity.RIGHT);
        restore.topMargin = dp(16);
        restore.rightMargin = dp(14);
        addView(showCamera, restore);

        zoomControls = new LinearLayout(context);
        zoomControls.setGravity(Gravity.CENTER);
        zoomControls.setBackground(CallControls.surface(context, 0xE61A2B2F, 22));
        LinearLayout.LayoutParams zoomSize = new LinearLayout.LayoutParams(-1, dp(44));
        zoomSize.topMargin = dp(7);
        previewColumn.addView(zoomControls, zoomSize);
        zoomOut = zoomButton("−", "Arka kamerayı uzaklaştır", -1);
        zoomValue = label("", 14);
        zoomValue.setGravity(Gravity.CENTER);
        zoomControls.addView(zoomValue, new LinearLayout.LayoutParams(0, -1, 1));
        zoomIn = zoomButton("+", "Arka kamerayı yakınlaştır", 1);

        controls = new CallControls(context, "Kamera", camera::switchCamera, audio::toggleSpeaker, mute, hangUp);
        controls.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xE600141A, 0x0000141A}));
        addView(controls, new LayoutParams(-1, -2, Gravity.BOTTOM));
    }

    void showCall(String caller, String detail, long connectedAt, String connection) {
        name.setText(caller);
        status.setText(detail);
        boolean connected = connectedAt >= 0;
        duration.setVisibility(connected ? VISIBLE : GONE);
        route.setVisibility(connected ? VISIBLE : GONE);
        if (connected) {
            if (duration.getBase() != connectedAt) duration.setBase(connectedAt);
            duration.start();
            route.setText(connection);
        } else {
            duration.stop();
        }
    }

    void showControls(boolean muted) {
        boolean front = camera.isFront();
        showVideoLabels();
        controls.showCamera(camera.canSwitch(), front ? "Arka kameraya geç" : "Ön kameraya geç");
        controls.showAudio(audio.isSpeakerOn(), muted);

        boolean canZoom = !remoteScreen && camera.canZoom();
        zoomControls.setVisibility(canZoom ? VISIBLE : GONE);
        if (canZoom) {
            int zoom = camera.zoomLevel();
            zoomValue.setText(String.format(TURKISH, "%.1f×", zoom / 2.0));
            zoomOut.setEnabled(zoom > CallCameraZoom.MIN);
            zoomIn.setEnabled(zoom < CallCameraZoom.MAX);
            zoomOut.setAlpha(zoomOut.isEnabled() ? 1f : .42f);
            zoomIn.setAlpha(zoomIn.isEnabled() ? 1f : .42f);
        }
    }

    private Button previewAction(String text, String description, boolean hide) {
        Button button = new Button(getContext());
        button.setAllCaps(false);
        button.setText(text);
        button.setTextSize(hide ? 26 : 13);
        button.setPadding(0, 0, 0, 0);
        button.setTextColor(Color.WHITE);
        button.setBackground(CallControls.ripple(getContext(), 0xE613352D, 22));
        button.setVisibility(GONE);
        CallControls.describe(button, description);
        button.setOnClickListener(view -> {
            if (!remoteScreen || !call.dualVideo || pictureInPicture) return;
            call.remoteCameraHidden = hide;
            previewVideo.clearImage();
            bindVideo();
        });
        return button;
    }

    void bindVideo() {
        updateVideoSizing();
        boolean separateCamera = remoteScreen && call.dualVideo;
        boolean canToggle = separateCamera && !pictureInPicture;
        hideCamera.setVisibility(canToggle && !call.remoteCameraHidden ? VISIBLE : GONE);
        showCamera.setVisibility(canToggle && !controlsHidden && call.remoteCameraHidden ? VISIBLE : GONE);
        if (canToggle && !call.remoteCameraHidden) {
            if (cameraPreview == null) {
                // A disabled or delayed camera should not cover the screen with an empty surface.
                previewColumn.setVisibility(INVISIBLE);
                cameraPreview = new VideoSink() {
                    private boolean waiting = true;
                    @Override public void onFrame(org.webrtc.VideoFrame frame) {
                        if (waiting) {
                            waiting = false;
                            post(() -> { if (cameraPreview == this) previewColumn.setVisibility(VISIBLE); });
                        }
                        previewVideo.onFrame(frame);
                    }
                };
            }
        } else {
            cameraPreview = null;
            previewColumn.setVisibility(pictureInPicture || remoteScreen ? GONE : VISIBLE);
        }
        if (pictureInPicture && call.screenSharing && call.dualVideo) videoSinks.accept(null, fullVideo, null);
        else if (separateCamera) videoSinks.accept(null, cameraPreview, fullVideo);
        else if (pictureInPicture || remoteScreen) videoSinks.accept(null, fullVideo, null);
        else videoSinks.accept(localFullscreen ? fullVideo : previewVideo,
                localFullscreen ? previewVideo : fullVideo, null);
    }

    void showPictureInPicture(boolean enabled) {
        if (pictureInPicture == enabled) return;
        pictureInPicture = enabled;
        showOverlays(!enabled);
        updateVideoSizing();
        fullVideo.clearImage();
        previewVideo.clearImage();
        showVideoLabels();
        bindVideo();
    }

    boolean controlsHidden() { return controlsHidden; }

    void showOverlays(boolean visible) {
        controlsHidden = !visible;
        top.setVisibility(visible ? VISIBLE : GONE);
        controls.setVisibility(visible ? VISIBLE : GONE);
        showCamera.setVisibility(visible && remoteScreen && call.dualVideo && call.remoteCameraHidden
                ? VISIBLE : GONE);
    }

    void showRemoteScreen(boolean sharing) {
        if (remoteScreen == sharing) return;
        remoteScreen = sharing;
        showOverlays(!pictureInPicture);
        preview.setContentDescription(sharing ? "Paylaşanın kamerası. Taşımak için sürükle."
                : "Küçük görüntü paneli. Yer değiştirmek için iki kez dokun.");
        fullVideo.clearImage();
        previewVideo.clearImage();
        updateVideoSizing();
        showVideoLabels();
        bindVideo();
    }

    private void updateVideoSizing() {
        sizeRenderer(fullVideo, remoteScreen && !(pictureInPicture && call.screenSharing && call.dualVideo));
    }

    private static void sizeRenderer(SurfaceViewRenderer view, boolean fit) {
        int size = fit ? LayoutParams.WRAP_CONTENT : LayoutParams.MATCH_PARENT;
        LayoutParams layout = (LayoutParams) view.getLayoutParams();
        if (layout.width != size || layout.height != size) {
            view.setScalingType(fit ? RendererCommon.ScalingType.SCALE_ASPECT_FIT
                    : RendererCommon.ScalingType.SCALE_ASPECT_FILL);
            layout.width = size;
            layout.height = size;
            layout.gravity = Gravity.CENTER;
            view.setLayoutParams(layout);
        }
    }

    private void swapVideo() {
        if (remoteScreen || pictureInPicture) return;
        localFullscreen = !localFullscreen;
        updateVideoSizing();
        fullVideo.clearImage();
        previewVideo.clearImage();
        showVideoLabels();
        bindVideo();
    }

    private void showVideoLabels() {
        boolean front = camera.isFront();
        fullVideo.setMirror(!pictureInPicture && !remoteScreen && localFullscreen && front);
        previewVideo.setMirror(!remoteScreen && !localFullscreen && front);
        lens.setText(remoteScreen ? "Paylaşan" : localFullscreen ? "Karşı taraf" :
                front ? "Ön kamera" : camera.isBack() ? "Arka kamera" : "Kamera");
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (!Float.isNaN(previewX)) movePreview(previewX, previewY);
    }

    private void movePreview(float x, float y) {
        float maxX = Math.max(0, getWidth() - previewColumn.getWidth());
        float maxY = Math.max(0, getHeight() - controls.getHeight() - previewColumn.getHeight());
        previewX = Math.max(0, Math.min(x, maxX));
        previewY = Math.max(0, Math.min(y, maxY));
        previewColumn.setX(previewX);
        previewColumn.setY(previewY);
    }

    private final class PreviewTouch implements OnTouchListener {
        private final int dragSlop = ViewConfiguration.get(getContext()).getScaledTouchSlop();
        private final int tapSlop = ViewConfiguration.get(getContext()).getScaledDoubleTapSlop();
        private float downX;
        private float downY;
        private float startX;
        private float startY;
        private boolean dragging;
        private boolean multiplePointers;
        private long lastTap = -1;
        private float lastTapX;
        private float lastTapY;

        @Override public boolean onTouch(View view, MotionEvent event) {
            float x = event.getRawX();
            float y = event.getRawY();
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = x;
                    downY = y;
                    startX = previewColumn.getX();
                    startY = previewColumn.getY();
                    dragging = false;
                    multiplePointers = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (multiplePointers) break;
                    if (!dragging && Math.hypot(x - downX, y - downY) <= dragSlop) break;
                    dragging = true;
                    lastTap = -1;
                    movePreview(startX + x - downX, startY + y - downY);
                    break;
                case MotionEvent.ACTION_UP:
                    if (dragging || multiplePointers || Math.hypot(x - downX, y - downY) > dragSlop) break;
                    long time = event.getEventTime();
                    if (lastTap >= 0 && time - lastTap <= ViewConfiguration.getDoubleTapTimeout()
                            && Math.hypot(x - lastTapX, y - lastTapY) <= tapSlop) {
                        lastTap = -1;
                        view.performClick();
                    } else {
                        lastTap = time;
                        lastTapX = x;
                        lastTapY = y;
                    }
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                    multiplePointers = true;
                    lastTap = -1;
                    break;
                case MotionEvent.ACTION_CANCEL:
                    lastTap = -1;
                    break;
                default:
                    break;
            }
            return true;
        }
    }

    void release() {
        cameraPreview = null;
        duration.stop();
        try {
            previewVideo.release();
        } finally {
            fullVideo.release();
        }
    }

    private SurfaceViewRenderer renderer() {
        SurfaceViewRenderer renderer = new SurfaceViewRenderer(getContext());
        // Secure both surfaces before attachment, including the first frame of a PiP projection.
        renderer.setSecure(true);
        renderer.setScalingType(RendererCommon.ScalingType.SCALE_ASPECT_FILL);
        renderer.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        return renderer;
    }

    private Button zoomButton(String symbol, String description, int step) {
        Button button = new Button(getContext());
        button.setText(symbol);
        button.setTextSize(19);
        button.setTextColor(Color.WHITE);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setMinimumHeight(0);
        button.setMinHeight(0);
        button.setPadding(0, 0, 0, 0);
        button.setBackground(CallControls.ripple(getContext(), Color.TRANSPARENT, 22));
        button.setStateListAnimator(null);
        CallControls.describe(button, description);
        button.setOnClickListener(view -> camera.adjustZoom(step));
        zoomControls.addView(button, new LinearLayout.LayoutParams(dp(44), -1));
        return button;
    }

    private TextView label(String text, int size) {
        TextView view = new TextView(getContext());
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(Color.WHITE);
        return view;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(getContext());
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
