package com.closecells.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

final class CaptionLayer extends View {
    private final MediaEdits edits;
    private final boolean video;
    private final Supplier<RectF> frame;
    private final BooleanSupplier hidden;
    private final Runnable checkpoint;
    private final Runnable tap;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int slop;
    private boolean accepted;
    private boolean moving;
    private float downX;
    private float downY;
    private float offsetX;
    private float offsetY;
    private long position;
    private EditCaption.Layout layout;

    CaptionLayer(Context context, MediaEdits edits, boolean video, Supplier<RectF> frame, BooleanSupplier hidden,
                 Runnable checkpoint, Runnable tap) {
        super(context);
        this.edits = edits;
        this.video = video;
        this.frame = frame;
        this.hidden = hidden;
        this.checkpoint = checkpoint;
        this.tap = tap;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    private boolean visible() {
        return !hidden.getAsBoolean() && !edits.caption.isEmpty()
                && (!video || edits.captionTrack().visibleAt(position));
    }

    void position(long millis) {
        boolean wasVisible = visible();
        position = millis;
        if (visible() != wasVisible) invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        layout = null;
        if (!visible()) return;
        RectF area = frame.get();
        if (area.isEmpty()) return;
        layout = EditCaption.layout(edits.captionTrack(), area, paint);
        int save = canvas.save();
        canvas.clipRect(area);
        EditCaption.draw(canvas, layout, paint);
        canvas.restoreToCount(save);
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!isEnabled()) return false;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                if (!visible() || layout == null) return false;
                RectF target = layout.bounds();
                target.inset(-slop, -slop);
                accepted = target.contains(event.getX(), event.getY());
                downX = event.getX();
                downY = event.getY();
                moving = false;
                offsetX = layout.x() - downX;
                offsetY = layout.y() - downY;
                return accepted;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!accepted) return false;
                if (!moving && Math.abs(event.getX() - downX) + Math.abs(event.getY() - downY) >= slop) {
                    checkpoint.run();
                    moving = true;
                }
                RectF area = frame.get();
                if (moving && !area.isEmpty() && layout != null) {
                    edits.captionX = CaptionTrack.center((event.getX() + offsetX - area.left) / area.width(),
                            area.width(), layout.width());
                    edits.captionY = CaptionTrack.center((event.getY() + offsetY - area.top) / area.height(),
                            area.height(), layout.height());
                    invalidate();
                }
                return true;
            }
            case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!accepted) return false;
                accepted = false;
                if (event.getActionMasked() == MotionEvent.ACTION_UP && !moving) performClick();
                return true;
            }
            default -> { return accepted; }
        }
    }

    @Override public boolean performClick() {
        super.performClick();
        tap.run();
        return true;
    }
}
