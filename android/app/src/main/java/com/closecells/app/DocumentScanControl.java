package com.closecells.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

final class DocumentScanControl extends LinearLayout {
    enum Icon { CLOSE, AUTO, MANUAL, CAPTURE, DELETE, ADD, SEND }

    private final TextView button;
    private final TextView label;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path line = new Path();
    private Icon icon;

    DocumentScanControl(Context context, Icon icon, String text, Runnable action) {
        super(context);
        setOrientation(VERTICAL);
        setGravity(Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        this.icon = icon;
        button = new TextView(context) {
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                float size = dp(26);
                int restore = canvas.save();
                canvas.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
                canvas.scale(size / 24, size / 24);
                drawIcon(canvas);
                canvas.restoreToCount(restore);
            }

            @Override public CharSequence getAccessibilityClassName() {
                return android.widget.Button.class.getName();
            }
        };
        boolean primary = icon == Icon.CAPTURE || icon == Icon.SEND;
        GradientDrawable background = new GradientDrawable();
        background.setShape(GradientDrawable.OVAL);
        background.setColor(primary ? 0xFF78E4C9 : 0xFF21413C);
        background.setStroke(dp(1), primary ? 0xFFA6F5E1 : 0xFF4C736C);
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x407FF5DD), background, null));
        button.setFocusable(true);
        button.setOnClickListener(v -> action.run());
        int diameter = dp(primary ? 58 : 50);
        LayoutParams buttonLayout = new LayoutParams(diameter, diameter);
        buttonLayout.topMargin = dp(primary ? 0 : 4);
        addView(button, buttonLayout);
        label = new TextView(context);
        label.setGravity(Gravity.CENTER);
        label.setTextSize(12);
        label.setTextColor(Color.WHITE);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        label.setPadding(dp(1), dp(4), dp(1), 0);
        addView(label, new LayoutParams(-1, -2));
        describe(text);
    }

    void describe(String text) {
        button.setContentDescription(text);
        label.setText(text);
    }

    void icon(Icon value) {
        icon = value;
        button.invalidate();
    }

    @Override public void setEnabled(boolean enabled) {
        super.setEnabled(enabled);
        button.setEnabled(enabled);
        setAlpha(enabled ? 1f : .42f);
    }

    private void drawIcon(Canvas canvas) {
        paint.setColor(icon == Icon.CAPTURE || icon == Icon.SEND ? 0xFF0C332C : Color.WHITE);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(1.8f);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        switch (icon) {
            case CLOSE -> {
                canvas.drawLine(6, 6, 18, 18, paint);
                canvas.drawLine(6, 18, 18, 6, paint);
            }
            case AUTO -> {
                path(canvas, 8, 4, 4, 4, 4, 8);
                path(canvas, 16, 4, 20, 4, 20, 8);
                path(canvas, 4, 16, 4, 20, 8, 20);
                path(canvas, 20, 16, 20, 20, 16, 20);
                path(canvas, 12, 8, 16, 12, 12, 16, 8, 12, 12, 8);
            }
            case MANUAL -> {
                canvas.drawRoundRect(3, 6, 21, 19, 2, 2, paint);
                canvas.drawCircle(12, 12.5f, 3, paint);
                canvas.drawLine(8, 3, 16, 3, paint);
            }
            case CAPTURE -> {
                canvas.drawCircle(12, 12, 10, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(12, 12, 6.5f, paint);
            }
            case DELETE -> {
                canvas.drawLine(4, 6, 20, 6, paint);
                path(canvas, 6, 6, 7, 21, 17, 21, 18, 6);
                canvas.drawLine(9, 3, 15, 3, paint);
                canvas.drawLine(10, 10, 10, 17, paint);
                canvas.drawLine(14, 10, 14, 17, paint);
            }
            case ADD -> {
                canvas.drawLine(5, 12, 19, 12, paint);
                canvas.drawLine(12, 5, 12, 19, paint);
            }
            case SEND -> {
                path(canvas, 3, 10, 21, 3, 15, 21, 11, 13, 3, 10);
                canvas.drawLine(11, 13, 21, 3, paint);
            }
        }
    }

    private void path(Canvas canvas, float... points) {
        line.rewind();
        line.moveTo(points[0], points[1]);
        for (int i = 2; i < points.length; i += 2) line.lineTo(points[i], points[i + 1]);
        canvas.drawPath(line, paint);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
