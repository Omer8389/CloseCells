package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import java.util.function.Consumer;

public final class ScreenSharePermissionActivity extends Activity {
    private static final String FROM_SMALL_WINDOW = "from-small-call-window";
    private static final String KEEP_PREVIEW = "keep-preview";
    private static final String CONSENT_REQUESTED = "consent-requested";
    private static final int SCREEN_SHARE_PERMISSION = 209;
    private boolean keepPreview;
    private boolean consentRequested;

    static Intent intent(Context context, String callId, boolean keepPreview) {
        return new Intent(context, ScreenSharePermissionActivity.class)
                .setData(Uri.fromParts("closecells-call", callId, null))
                .putExtra(CallActivity.ID, callId)
                .putExtra(KEEP_PREVIEW, keepPreview)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static PendingIntent pictureInPictureAction(Context context, String callId) {
        return PendingIntent.getActivity(context, 0, intent(context, callId, true)
                .putExtra(FROM_SMALL_WINDOW, true), PendingIntent.FLAG_IMMUTABLE);
    }

    static void choosePreview(Activity activity, Consumer<Boolean> choice, Runnable onCancel) {
        String explanation = Build.VERSION.SDK_INT >= 34
                ? "Android seçenek sunarsa, küçük pencereyi yayının dışında tutmak için tek bir uygulama seç. "
                        + "Tüm ekranı paylaşırsan, pencerenin kapladığı alan siyah görünebilir."
                : "Karşı tarafı küçük pencerede izleyebilirsin. "
                        + "Tam ekran paylaşımında pencerenin kapladığı alan karşı tarafta siyah görünebilir.";
        new AlertDialog.Builder(activity).setTitle("Ekranı paylaş")
                .setMessage(explanation)
                .setPositiveButton("Küçük pencereyle", (dialog, which) -> choice.accept(true))
                .setNeutralButton("Penceresiz", (dialog, which) -> choice.accept(false))
                .setNegativeButton("Vazgeç", (dialog, which) -> { if (onCancel != null) onCancel.run(); })
                .setOnCancelListener(dialog -> { if (onCancel != null) onCancel.run(); })
                .show();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!canStartSharing()) {
            finish();
            return;
        }
        if (state != null && state.getBoolean(CONSENT_REQUESTED)) {
            consentRequested = true;
            keepPreview = state.getBoolean(KEEP_PREVIEW);
        } else if (fromSmallWindow()) {
            if (!MessageService.hasCallPreview(getIntent().getStringExtra(CallActivity.ID))) finish();
            else choosePreview(this, this::requestProjection, this::finish);
        } else {
            requestProjection(getIntent().getBooleanExtra(KEEP_PREVIEW, false));
        }
    }

    private void requestProjection(boolean withPreview) {
        String callId = getIntent().getStringExtra(CallActivity.ID);
        keepPreview = withPreview && MessageService.hasCallPreview(callId);
        if (withPreview && !keepPreview) {
            Toast.makeText(this, "Küçük pencere açılamadı.", Toast.LENGTH_SHORT).show();
        }
        if (!canStartSharing() || !MessageService.prepareScreenShare(callId, keepPreview)) {
            finish();
            return;
        }
        MediaProjectionManager projection = getSystemService(MediaProjectionManager.class);
        if (projection != null) {
            try {
                startActivityForResult(projection.createScreenCaptureIntent(), SCREEN_SHARE_PERMISSION);
                consentRequested = true;
                return;
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                // The system's screen sharing permission prompt isn't available.
            }
        }
        Toast.makeText(this, "Ekran paylaşımı açılamadı.", Toast.LENGTH_SHORT).show();
        returnToCall();
        finish();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putBoolean(CONSENT_REQUESTED, consentRequested);
        state.putBoolean(KEEP_PREVIEW, keepPreview);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != SCREEN_SHARE_PERMISSION) return;
        if (result == RESULT_OK && data != null && canStartSharing()) {
            String callId = getIntent().getStringExtra(CallActivity.ID);
            if (!MessageService.startScreenShare(callId, data, keepPreview)) {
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
