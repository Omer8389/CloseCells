package com.closecells.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;

final class CallControls extends LinearLayout {
    static final int CONTROL = 0xEE273438;
    private static final int ACTIVE = 0xFFC4ECD9;
    static final int END = 0xFFBC3545;
    static final int ACCEPT = 0xFF227955;

    private final ImageButton camera;
    private final ImageButton speaker;
    private final ImageButton microphone;

    CallControls(Context context, String cameraLabel, Runnable cameraAction,
                 Runnable speakerAction, Runnable mute, Runnable hangUp) {
        super(context);
        setGravity(Gravity.CENTER);
        setPadding(0, dp(context, 18), 0, dp(context, 18));
        camera = cameraAction == null ? null
                : roundAction(this, R.drawable.ic_call_camera_switch, cameraLabel, CONTROL, cameraAction);
        speaker = roundAction(this, R.drawable.ic_call_speaker, "Hoparlör", CONTROL, speakerAction);
        microphone = roundAction(this, R.drawable.ic_call_microphone, "Mikrofon", CONTROL, mute);
        describe(roundAction(this, R.drawable.ic_call_end, "Bitir", END, hangUp), "Aramayı bitir");
    }

    void showAudio(boolean speakerOn, boolean muted) {
        tint(speaker, speakerOn);
        describe(speaker, speakerOn ? "Hoparlörü kapat" : "Hoparlörü aç");
        tint(microphone, muted);
        describe(microphone, muted ? "Mikrofonu aç" : "Mikrofonu kapat");
    }

    void showCamera(boolean enabled, String description) {
        if (camera == null) return;
        camera.setEnabled(enabled);
        camera.setAlpha(enabled ? 1f : .48f);
        describe(camera, description);
    }

    static ImageButton roundAction(LinearLayout row, int icon, String caption, int fill, Runnable action) {
        Context context = row.getContext();
        LinearLayout item = new LinearLayout(context);
        item.setOrientation(VERTICAL);
        item.setGravity(Gravity.CENTER_HORIZONTAL);
        row.addView(item, new LayoutParams(dp(context, 70), -2));
        ImageButton button = new ImageButton(context);
        button.setImageResource(icon);
        button.setColorFilter(Color.WHITE);
        button.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
        int padding = dp(context, 14);
        button.setPadding(padding, padding, padding, padding);
        button.setBackground(ripple(context, fill, 28));
        describe(button, caption);
        button.setOnClickListener(view -> action.run());
        item.addView(button, new LayoutParams(dp(context, 56), dp(context, 56)));
        TextView label = new TextView(context);
        label.setText(caption);
        label.setTextSize(11);
        label.setTextColor(Color.WHITE);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, dp(context, 5), 0, 0);
        label.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        item.addView(label);
        return button;
    }

    private void tint(ImageButton button, boolean active) {
        if (button.isSelected() == active) return;
        button.setSelected(active);
        button.setBackground(ripple(getContext(), active ? ACTIVE : CONTROL, 28));
        button.setColorFilter(active ? 0xFF123A30 : Color.WHITE);
    }

    static void describe(View view, String description) {
        view.setContentDescription(description);
        view.setTooltipText(description);
    }

    static RippleDrawable ripple(Context context, int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x55FFFFFF),
                surface(context, color, radius), surface(context, Color.WHITE, radius));
    }

    static GradientDrawable surface(Context context, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(Math.round(radius * context.getResources().getDisplayMetrics().density));
        return shape;
    }

    private static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
