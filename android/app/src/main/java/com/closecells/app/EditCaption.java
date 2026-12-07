package com.closecells.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;

final class EditCaption {
    static final int MAX_LENGTH = 36;

    private EditCaption() { }

    static Layout layout(CaptionTrack caption, RectF frame, Paint paint) {
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextAlign(Paint.Align.CENTER);
        float font = Math.min(frame.width(), frame.height()) * .072f;
        paint.setTextSize(font);
        float textWidth = paint.measureText(caption.text());
        float maxWidth = frame.width() * .96f;
        if (textWidth + font * .65f > maxWidth) {
            font *= maxWidth / (textWidth + font * .65f);
            paint.setTextSize(font);
            textWidth = paint.measureText(caption.text());
        }
        Paint.FontMetrics metrics = paint.getFontMetrics();
        float width = textWidth + font * .65f;
        float height = metrics.descent - metrics.ascent + font * .32f;
        float x = frame.left + CaptionTrack.center(caption.x(), frame.width(), width) * frame.width();
        float y = frame.top + CaptionTrack.center(caption.y(), frame.height(), height) * frame.height();
        return new Layout(caption.text(), width, height, x, y, font, (metrics.ascent + metrics.descent) / 2);
    }

    static void draw(Canvas canvas, Layout layout, Paint paint) {
        RectF bounds = layout.bounds();
        paint.setColor(0x990A1511);
        float corner = layout.font() * .26f;
        canvas.drawRoundRect(bounds, corner, corner, paint);
        paint.setColor(0xFFFFFFFF);
        paint.setTextSize(layout.font());
        paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(layout.text(), layout.x(), layout.y() - layout.baselineOffset(), paint);
    }

    record Layout(String text, float width, float height, float x, float y, float font, float baselineOffset) {
        RectF bounds() { return new RectF(x - width / 2, y - height / 2, x + width / 2, y + height / 2); }

        Layout at(float x, float y) {
            return new Layout(text, width, height, x, y, font, baselineOffset);
        }
    }
}
