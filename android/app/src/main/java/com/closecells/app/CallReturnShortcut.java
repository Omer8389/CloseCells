package com.closecells.app;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.WindowManager;
import android.widget.ImageButton;
import android.widget.Toast;

final class CallReturnShortcut {
    private static final String TAG = "CloseCellsCalls";
    private final Context context;
    private final WindowManager windows;
    private ImageButton button;
    private String callId;

    CallReturnShortcut(Context context) {
        this.context = context;
        windows = context.getSystemService(WindowManager.class);
    }

    void update(Calls.Call call, boolean fullCallScreenVisible) {
        if (call == null || call.connectedAt < 0 || call.stage == Calls.Stage.ENDED
                || fullCallScreenVisible || call.screenSharing || !Settings.canDrawOverlays(context)) {
            hide();
            return;
        }
        callId = call.id;
        if (button != null || windows == null) return;

        ImageButton shortcut = new ImageButton(context);
        shortcut.setImageResource(R.drawable.ic_voice);
        shortcut.setColorFilter(Color.WHITE);
        shortcut.setPadding(dp(12), dp(12), dp(12), dp(12));
        shortcut.setScaleType(ImageButton.ScaleType.CENTER_INSIDE);
        shortcut.setBackground(CallControls.ripple(context, 0xFF136B50, 24));
        CallControls.describe(shortcut, "CloseCells görüşmesine dön");
        shortcut.setOnClickListener(view -> openCall());

        WindowManager.LayoutParams layout = new WindowManager.LayoutParams(dp(48), dp(48),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT);
        layout.gravity = Gravity.TOP | Gravity.LEFT;
        layout.x = dp(8);
        layout.y = dp(4);
        layout.setTitle("CloseCells görüşmesine dön");
        try {
            windows.addView(shortcut, layout);
            button = shortcut;
        } catch (WindowManager.BadTokenException | WindowManager.InvalidDisplayException
                 | SecurityException unavailable) {
            Log.d(TAG, "Call return shortcut could not be shown", unavailable);
        }
    }

    private void openCall() {
        Calls.Call call = MessageService.currentCall();
        if (call == null || !call.id.equals(callId) || call.stage == Calls.Stage.ENDED) {
            hide();
            return;
        }
        try {
            context.startActivity(CallActivity.intent(context, call.id, false));
        } catch (ActivityNotFoundException | SecurityException blocked) {
            Toast.makeText(context, "CloseCells bildirimine dokunarak görüşmeye dön.", Toast.LENGTH_SHORT).show();
        }
    }

    void hide() {
        callId = null;
        ImageButton previous = button;
        button = null;
        if (previous == null) return;
        try {
            windows.removeViewImmediate(previous);
        } catch (IllegalArgumentException removed) {
            Log.d(TAG, "Call return shortcut was already dismissed", removed);
        }
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}
