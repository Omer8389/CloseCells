package com.closecells.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.Collections;

final class VideoTimeline extends View {
    enum Handle { START, END, PLAYHEAD }

    interface Listener {
        void started(Handle handle);
        void moved(Handle handle, int time, boolean finished);
    }

    private static final int START_EARLIER = 0x01027910;
    private static final int START_LATER = 0x01027911;
    private static final int END_EARLIER = 0x01027912;
    private static final int END_LATER = 0x01027913;
    private static final int MINT = 0xFF81E5CA;

    private final int duration;
    private final Listener listener;
    private final int accent;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final RectF track = new RectF();
    private final RectF tile = new RectF();
    private final RectF thumb = new RectF();
    private List<Bitmap> thumbnails = Collections.emptyList();
    private Handle touched;
    private int start;
    private int end;
    private int cursor;
    private int windowStart;
    private int windowEnd;

    VideoTimeline(Context context, int duration, boolean caption, Listener listener) {
        super(context);
        this.duration = Math.max(1, duration);
        this.listener = listener;
        accent = caption ? 0xFFEAC488 : MINT;
        windowEnd = this.duration;
        end = duration;
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        setContentDescription(caption ? "Yazının görünme aralığı. Başlangıç ve bitiş kollarını sürükle."
                : "Video zaman çizelgesi. Başlangıç ve bitiş kollarını sürükle.");
    }

    void window(int from, int to) {
        windowStart = from;
        windowEnd = Math.max(from + 1, to);
        invalidate();
    }

    void thumbnails(List<Bitmap> frames) {
        thumbnails = frames;
        invalidate();
    }

    void markers(int start, int end, int cursor) {
        if (this.start == start && this.end == end && this.cursor == cursor) return;
        this.start = start;
        this.end = end;
        this.cursor = cursor;
        invalidate();
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        track.set(dp(12), dp(9), w - dp(12), h - dp(9));
    }

    @Override protected void onDraw(Canvas canvas) {
        if (track.width() <= 0 || track.height() <= 0) return;
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(0xFF28443D);
        canvas.drawRoundRect(track, dp(9), dp(9), paint);
        int clip = canvas.save();
        canvas.clipRect(track);
        for (int i = 0; i < thumbnails.size(); i++) {
            Bitmap frame = thumbnails.get(i);
            float left = x((float) duration * i / thumbnails.size());
            float right = x((float) duration * (i + 1) / thumbnails.size());
            if (right < track.left || left > track.right) continue;
            tile.set(left, track.top, right, track.bottom);
            if (frame != null && !frame.isRecycled()) {
                int cell = canvas.save();
                canvas.clipRect(tile);
                float scale = Math.max(tile.width() / frame.getWidth(), tile.height() / frame.getHeight());
                float x = frame.getWidth() * scale / 2;
                float y = frame.getHeight() * scale / 2;
                thumb.set(tile.centerX() - x, tile.centerY() - y, tile.centerX() + x, tile.centerY() + y);
                canvas.drawBitmap(frame, null, thumb, paint);
                canvas.restoreToCount(cell);
            }
        }
        float left = x(start);
        float right = x(end);
        paint.setColor(0xAD091C18);
        canvas.drawRect(track.left, track.top, left, track.bottom, paint);
        canvas.drawRect(right, track.top, track.right, track.bottom, paint);
        canvas.restoreToCount(clip);
        paint.setColor(accent);
        paint.setStrokeWidth(dp(2));
        canvas.drawLine(left, track.top, right, track.top, paint);
        canvas.drawLine(left, track.bottom, right, track.bottom, paint);
        handle(canvas, left);
        handle(canvas, right);
        paint.setColor(Color.WHITE);
        float playhead = x(Math.max(windowStart, Math.min(cursor, windowEnd)));
        canvas.drawRoundRect(playhead - dp(1.25f), track.top - dp(5),
                playhead + dp(1.25f), track.bottom + dp(5), dp(1), dp(1), paint);
    }

    private void handle(Canvas canvas, float x) {
        paint.setColor(accent);
        canvas.drawRoundRect(x - dp(6), track.top - dp(1), x + dp(6), track.bottom + dp(1),
                dp(6), dp(6), paint);
        paint.setColor(0xFF112A25);
        canvas.drawRoundRect(x - dp(1), track.centerY() - dp(6), x + dp(1), track.centerY() + dp(6),
                dp(1), dp(1), paint);
    }

    private float x(float time) { return track.left + track.width() * (time - windowStart) / (windowEnd - windowStart); }

    private int time(float position) {
        return windowStart + Math.round((windowEnd - windowStart)
                * MediaEdits.clamp((position - track.left) / track.width(), 0, 1));
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled() || track.width() <= 0) return false;
        float px = event.getX();
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                float left = Math.abs(px - x(start));
                float right = Math.abs(px - x(end));
                touched = Math.min(left, right) <= dp(23) ? (left <= right ? Handle.START : Handle.END) : Handle.PLAYHEAD;
                getParent().requestDisallowInterceptTouchEvent(true);
                listener.started(touched);
                if (touched == Handle.PLAYHEAD) listener.moved(touched, time(px), false);
                return true;
            }
            case MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP -> {
                if (touched == null) return false;
                boolean finished = event.getActionMasked() == MotionEvent.ACTION_UP;
                listener.moved(touched, time(px), finished);
                if (finished) {
                    touched = null;
                    performClick();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL -> {
                if (touched != null) listener.moved(touched, touched == Handle.START ? start
                        : touched == Handle.END ? end : cursor, true);
                touched = null;
                return true;
            }
            default -> { return touched != null; }
        }
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(START_EARLIER, "Başlangıcı 0,1 saniye geri al"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(START_LATER, "Başlangıcı 0,1 saniye ilerlet"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(END_EARLIER, "Bitişi 0,1 saniye geri al"));
        info.addAction(new AccessibilityNodeInfo.AccessibilityAction(END_LATER, "Bitişi 0,1 saniye ilerlet"));
    }

    @Override public boolean performAccessibilityAction(int action, android.os.Bundle arguments) {
        if (isEnabled() && action >= START_EARLIER && action <= END_LATER) {
            Handle handle = action <= START_LATER ? Handle.START : Handle.END;
            int position = handle == Handle.START ? start : end;
            int offset = action == START_EARLIER || action == END_EARLIER ? -100 : 100;
            listener.started(handle);
            listener.moved(handle, position + offset, true);
            return true;
        }
        return super.performAccessibilityAction(action, arguments);
    }

    private float dp(float value) { return value * getResources().getDisplayMetrics().density; }
}
