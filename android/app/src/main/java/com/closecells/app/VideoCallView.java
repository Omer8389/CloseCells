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
import java.util.function.BiConsumer;

final class VideoCallView extends FrameLayout {
    private static final Locale TURKISH = Locale.forLanguageTag("tr-TR");

    private final SurfaceViewRenderer fullVideo;
    private final SurfaceViewRenderer previewVideo;
    private final BiConsumer<VideoSink, VideoSink> videoSinks;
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
    private final LinearLayout zoomControls;
    private final TextView zoomValue;
    private final Button zoomOut;
    private final Button zoomIn;
    private boolean localFullscreen;
    private boolean remoteScreen;
    private boolean pictureInPicture;
    private float previewX = Float.NaN;
    private float previewY;

    VideoCallView(Context context, CallMedia media, Runnable mute, Runnable hangUp,
                  BiConsumer<VideoSink, VideoSink> videoSinks) {
        super(context);
        setBackgroundColor(Color.BLACK);
        camera = media.camera();
        audio = media.audioOutput();
        this.videoSinks = videoSinks;
        fullVideo = renderer(false);
        previewVideo = renderer(true);
        fullVideo.init(media.eglContext(), null);
        try {
            previewVideo.init(media.eglContext(), null);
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
        FrameLayout preview = new FrameLayout(context);
        preview.setBackground(CallControls.surface(context, 0xD913252A, 5));
        preview.setPadding(dp(2), dp(2), dp(2), dp(2));
        preview.addView(previewVideo, new LayoutParams(-1, -1));
        preview.setContentDescription("Küçük görüntü paneli. Yer değiştirmek için iki kez dokun.");
        preview.setOnClickListener(view -> swapVideo());
        preview.setOnTouchListener(new PreviewTouch());
        lens = label("", 12);
        lens.setGravity(Gravity.CENTER);
        lens.setBackgroundColor(0xB313252A);
        preview.addView(lens, new LayoutParams(-1, dp(25), Gravity.BOTTOM));
        previewColumn.addView(preview, new LinearLayout.LayoutParams(-1, dp(124)));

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

        boolean canZoom = camera.canZoom();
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

    void bindVideo() {
        // Keep the renderers in their existing layers when exchanging the two video tracks.
        if (pictureInPicture || remoteScreen) videoSinks.accept(null, fullVideo);
        else videoSinks.accept(localFullscreen ? fullVideo : previewVideo, localFullscreen ? previewVideo : fullVideo);
    }

    void showPictureInPicture(boolean enabled) {
        if (pictureInPicture == enabled) return;
        pictureInPicture = enabled;
        int visibility = enabled ? GONE : VISIBLE;
        top.setVisibility(visibility);
        previewColumn.setVisibility(enabled || remoteScreen ? GONE : VISIBLE);
        controls.setVisibility(visibility);
        updateVideoSizing();
        fullVideo.clearImage();
        previewVideo.clearImage();
        showVideoLabels();
        bindVideo();
    }

    void showRemoteScreen(boolean sharing) {
        if (remoteScreen == sharing) return;
        remoteScreen = sharing;
        // The sender still receives our camera. Locally show only the shared display.
        previewColumn.setVisibility(pictureInPicture || sharing ? GONE : VISIBLE);
        fullVideo.clearImage();
        previewVideo.clearImage();
        updateVideoSizing();
        showVideoLabels();
        bindVideo();
    }

    private void updateVideoSizing() {
        sizeRenderer(fullVideo, remoteScreen);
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
        previewVideo.setMirror(!localFullscreen && front);
        lens.setText(localFullscreen ? "Karşı taraf" : front ? "Ön kamera" : camera.isBack() ? "Arka kamera" : "Kamera");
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
        duration.stop();
        try {
            previewVideo.release();
        } finally {
            fullVideo.release();
        }
    }

    private SurfaceViewRenderer renderer(boolean preview) {
        SurfaceViewRenderer renderer = new SurfaceViewRenderer(getContext());
        // Secure both surfaces before attachment, including the first frame of a PiP projection.
        renderer.setSecure(true);
        if (preview) renderer.setZOrderMediaOverlay(true);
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
