package com.closecells.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

public final class ScreenSharePermissionActivity extends Activity {
    private static final String FROM_SMALL_WINDOW = "from-small-call-window";
    private static final int SCREEN_SHARE_PERMISSION = 209;

    static Intent intent(Context context, String callId) {
        return new Intent(context, ScreenSharePermissionActivity.class)
                .setData(Uri.fromParts("closecells-call", callId, null))
                .putExtra(CallActivity.ID, callId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static PendingIntent pictureInPictureAction(Context context, String callId) {
        return PendingIntent.getActivity(context, 0, intent(context, callId)
                .putExtra(FROM_SMALL_WINDOW, true), PendingIntent.FLAG_IMMUTABLE);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!canStartSharing()) {
            finish();
            return;
        }
        if (state != null) return;
        // The whole display includes PiP. Remove it before the system consent
        // prompt so neither a reflection nor a protected black tile is recorded.
        if (!MessageService.prepareScreenShare(getIntent().getStringExtra(CallActivity.ID), fromSmallWindow())) {
            finish();
            return;
        }
        MediaProjectionManager projection = getSystemService(MediaProjectionManager.class);
        if (projection != null) {
            try {
                startActivityForResult(projection.createScreenCaptureIntent(), SCREEN_SHARE_PERMISSION);
                return;
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                // The system's screen sharing permission prompt isn't available.
            }
        }
        Toast.makeText(this, "Ekran paylaşımı açılamadı.", Toast.LENGTH_SHORT).show();
        returnToCall();
        finish();
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SCREEN_SHARE_PERMISSION) return;
        if (result == RESULT_OK && data != null && canStartSharing()) {
            String callId = getIntent().getStringExtra(CallActivity.ID);
            if (!MessageService.startScreenShare(callId, data)) {
                Toast.makeText(this, "Ekran paylaşımı başlatılamadı.", Toast.LENGTH_SHORT).show();
                returnToCall();
            } else if (!fromSmallWindow()) {
                CallActivity.showPhoneHome(this);
            }
        } else returnToCall();
        finish();
    }

    private void returnToCall() {
        Calls.Call call = MessageService.currentCall();
        if (call != null && call.id.equals(getIntent().getStringExtra(CallActivity.ID))) {
            startActivity(CallActivity.intent(this, call.id, false));
        }
    }

    private boolean canStartSharing() {
        Calls.Call call = MessageService.currentCall();
        String callId = getIntent().getStringExtra(CallActivity.ID);
        return call != null && call.id.equals(callId) && call.video && !call.screenSharing
                && call.stage == Calls.Stage.CONNECTED;
    }

    private boolean fromSmallWindow() {
        return getIntent().getBooleanExtra(FROM_SMALL_WINDOW, false);
    }
}
