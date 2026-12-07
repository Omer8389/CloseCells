package com.closecells.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;

final class PhotoPreview extends View {
    private final MediaEdits edits;
    private final MediaEdits original = new MediaEdits();
    private final Runnable changed;
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ScaleGestureDetector pinch;
    private Bitmap source;
    private Bitmap filtered;
    private RectF visible = new RectF();
    private boolean framing;
    private boolean comparing;
    private boolean moved;
    private final int touchSlop;
    private float touchX;
    private float touchY;

    PhotoPreview(Context context, MediaEdits edits, Runnable changed) {
        super(context);
        this.edits = edits;
        this.changed = changed;
        touchSlop = ViewConfiguration.get(context).getScaledTouchSlop();
        setContentDescription("Fotoğraf önizlemesi");
        grid.setColor(0x88FFFFFF);
        grid.setStrokeWidth(getResources().getDisplayMetrics().density);
        pinch = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScaleBegin(ScaleGestureDetector detector) {
                markChanged();
                return true;
            }
            @Override public boolean onScale(ScaleGestureDetector detector) {
                edits.zoom = MediaEdits.clamp(edits.zoom * detector.getScaleFactor(), 1, 4);
                invalidate();
                return true;
            }
        });
    }

    void images(Bitmap source, Bitmap filtered) {
        this.source = source;
        this.filtered = filtered;
        invalidate();
    }

    void framing(boolean value) {
        framing = value;
        invalidate();
    }

    void comparing(boolean value) {
        comparing = value;
        invalidate();
    }

    RectF frameBounds() {
        if (source == null || getWidth() <= 0 || getHeight() <= 0) return new RectF();
        return PhotoEdits.fit(source, comparing ? original : edits, getWidth(), getHeight());
    }

    boolean isComparing() { return comparing; }

    @Override protected void onDraw(Canvas canvas) {
        if (source == null || getWidth() <= 0 || getHeight() <= 0) return;
        MediaEdits display = comparing ? original : edits;
        Bitmap image = comparing || filtered == null ? source : filtered;
        visible = PhotoEdits.fit(image, display, getWidth(), getHeight());
        PhotoEdits.drawImage(canvas, image, display, visible);
        PhotoEdits.vignette(canvas, display, visible);
        if (framing && !comparing) {
            for (int i = 1; i <= 2; i++) {
                float x = visible.left + visible.width() * i / 3;
                float y = visible.top + visible.height() * i / 3;
                canvas.drawLine(x, visible.top, x, visible.bottom, grid);
                canvas.drawLine(visible.left, y, visible.right, y, grid);
            }
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (!framing || !isEnabled() || source == null || comparing) return false;
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            if (!visible.contains(event.getX(), event.getY())) return false;
            moved = false;
            touchX = event.getX();
            touchY = event.getY();
        }
        pinch.onTouchEvent(event);
        if (event.getActionMasked() == MotionEvent.ACTION_MOVE && event.getPointerCount() == 1
                && !pinch.isInProgress()) {
            if (!moved && Math.abs(event.getX() - touchX) + Math.abs(event.getY() - touchY) < touchSlop) return true;
            markChanged();
            edits.panX = MediaEdits.clamp(edits.panX + 2 * (event.getX() - touchX) / visible.width(), -1, 1);
            edits.panY = MediaEdits.clamp(edits.panY + 2 * (event.getY() - touchY) / visible.height(), -1, 1);
            touchX = event.getX();
            touchY = event.getY();
            invalidate();
        } else if (event.getActionMasked() == MotionEvent.ACTION_POINTER_UP) {
            int remaining = event.getActionIndex() == 0 ? 1 : 0;
            touchX = event.getX(remaining);
            touchY = event.getY(remaining);
        } else if (event.getActionMasked() == MotionEvent.ACTION_UP) {
            performClick();
        }
        return true;
    }

    private void markChanged() {
        if (moved) return;
        changed.run();
        moved = true;
    }

    @Override public boolean performClick() { return super.performClick(); }
}
