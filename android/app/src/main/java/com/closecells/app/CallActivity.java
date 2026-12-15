package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.PictureInPictureParams;
import android.app.RemoteAction;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.util.Rational;
import android.view.Gravity;
import android.view.View;
import android.provider.Settings;
import android.view.WindowManager;
import android.widget.Chronometer;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Collections;

public final class CallActivity extends Activity {
    static final String ID = "call-id";
    private static final String SHOW = "com.closecells.app.SHOW_CALL";
    private static final String INCOMING = "com.closecells.app.INCOMING_CALL";
    private static final String ANSWER = "com.closecells.app.ANSWER_CALL";
    private static final int FOREST = Color.rgb(16, 61, 53);

    private String id;
    private TextView title;
    private TextView status;
    private Chronometer duration;
    private TextView connectionRoute;
    private FrameLayout content;
    private LinearLayout standardScreen;
    private VideoCallView videoScreen;
    private CallControls audioControls;
    private LinearLayout incomingControls;
    private LinearLayout waitingControls;
    private LinearLayout finishedControls;
    private ImageButton shortcut;
    private LinearLayout shortcutMenu;
    private Button share;
    private Button notificationSettings;
    private boolean leavingForProjection;
    private boolean answerOnFocus;
    private boolean incomingScreen;
    private boolean answerAttempted;
    private boolean ended;

    static Intent intent(Context context, String id, boolean answer) {
        return new Intent(context, CallActivity.class).setAction(answer ? ANSWER : SHOW)
                .putExtra(ID, id).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_NEW_TASK);
    }

    static Intent incomingIntent(Context context, String id) {
        return intent(context, id, false).setAction(INCOMING);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(FOREST);
        getWindow().setNavigationBarColor(FOREST);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT < 27) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON);
        }
        readIntent(getIntent());
        createScreen();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (INCOMING.equals(intent.getAction()) && !isRingingIncoming(intent)) return;
        Calls.Call current = MessageService.currentCall();
        if (current != null && !current.id.equals(intent.getStringExtra(ID))) return;
        closeShortcuts();
        if (!java.util.Objects.equals(intent.getStringExtra(ID), id)) releaseVideo();
        setIntent(intent);
        readIntent(intent);
        refresh();
        if (hasWindowFocus()) answerIfRequested();
    }

    private void readIntent(Intent intent) {
        id = intent.getStringExtra(ID);
        answerOnFocus = ANSWER.equals(intent.getAction());
        incomingScreen = INCOMING.equals(intent.getAction());
        answerAttempted = false;
        ended = false;
    }

    private boolean isRingingIncoming(Intent intent) {
        Calls.Call call = MessageService.currentCall();
        return call != null && call.id.equals(intent.getStringExtra(ID)) && !call.outgoing
                && call.stage == Calls.Stage.RINGING;
    }

    @Override protected void onStart() {
        super.onStart();
        MessageService.attachCallScreen(this);
        refresh();
    }

    @Override protected void onResume() {
        super.onResume();
        updateNotificationWarning();
        MessageService.refreshCallNotification(id);
        MessageService.callScreenModeChanged(this);
        Calls.Call call = MessageService.currentCall();
        if (call != null && call.id.equals(id) && call.media != null && call.media.camera() != null) {
            call.media.camera().resumeIfNeeded();
        }
    }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (Build.VERSION.SDK_INT >= 31 || isFinishing() || isInPictureInPictureMode()) return;
        Calls.Call call = MessageService.currentCall();
        if (canMinimizeVideo(call)) enterSmallCallWindow(call);
    }

    @Override protected void onStop() {
        closeShortcuts();
        duration.stop();
        releaseVideo();
        MessageService.detachCallScreen(this, id);
        super.onStop();
    }

    @Override public void onPictureInPictureModeChanged(boolean inPictureInPicture, Configuration configuration) {
        super.onPictureInPictureModeChanged(inPictureInPicture, configuration);
        if (videoScreen != null) videoScreen.showPictureInPicture(inPictureInPicture);
        closeShortcuts();
        updateNotificationWarning();
        MessageService.callScreenModeChanged(this);
        if (inPictureInPicture) MessageService.refreshCallNotification(id);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) answerIfRequested();
    }

    private void answerIfRequested() {
        if (!answerOnFocus) return;
        answerOnFocus = false;
        getIntent().setAction(SHOW);
        answer();
    }

    private void refresh() {
        Calls.Call call = MessageService.currentCall();
        if (call != null && call.id.equals(id)) changed(call, "");
        else if (!ended) {
            if (incomingScreen) finish();
            else endScreen("Bu arama artık etkin değil.");
        }
    }

    private void createScreen() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(16));
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setBackgroundColor(FOREST);
        title = label(24);
        title.setTypeface(null, Typeface.BOLD);
        root.addView(title, new LinearLayout.LayoutParams(-1, -2));
        status = label(17);
        status.setPadding(0, dp(6), 0, dp(8));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        duration = new Chronometer(this);
        duration.setTextSize(22);
        duration.setFormat("Süre %s");
        duration.setTextColor(Color.WHITE);
        duration.setGravity(Gravity.CENTER);
        duration.setVisibility(View.GONE);
        root.addView(duration, new LinearLayout.LayoutParams(-1, -2));
        connectionRoute = label(14);
        connectionRoute.setVisibility(View.GONE);
        root.addView(connectionRoute, new LinearLayout.LayoutParams(-1, -2));

        root.addView(new View(this), new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout controls = new LinearLayout(this);
        controls.setOrientation(LinearLayout.VERTICAL);
        incomingControls = addActionRow(controls);
        CallControls.roundAction(incomingControls, R.drawable.ic_call_end, "Reddet", CallControls.END, this::hangUp);
        CallControls.roundAction(incomingControls, R.drawable.ic_voice, "Kabul et", CallControls.ACCEPT, this::answer);
        waitingControls = addActionRow(controls);
        CallControls.roundAction(waitingControls, R.drawable.ic_call_end, "Aramayı bitir", CallControls.END, this::hangUp);
        finishedControls = addActionRow(controls);
        CallControls.roundAction(finishedControls, R.drawable.ic_call_close, "Kapat", CallControls.CONTROL, this::hangUp);
        audioControls = new CallControls(this, "Kamera", this::confirmVideoCall, this::toggleSpeaker,
                () -> MessageService.muteCall(id), this::hangUp);
        audioControls.setVisibility(View.GONE);
        controls.addView(audioControls, new LinearLayout.LayoutParams(-1, -2));
        root.addView(controls, new LinearLayout.LayoutParams(-1, -2));
        standardScreen = root;
        content = new FrameLayout(this);
        content.addView(standardScreen, new FrameLayout.LayoutParams(-1, -1));
        notificationSettings = shortcutButton("Görüşme bildirimini aç", this::openCallReturnSettings);
        notificationSettings.setVisibility(View.GONE);
        notificationSettings.setBackground(CallControls.ripple(this, 0xF07B4106, 18));
        FrameLayout.LayoutParams warning = new FrameLayout.LayoutParams(-2, dp(48),
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        warning.bottomMargin = dp(102);
        content.addView(notificationSettings, warning);
        createShortcuts();
        setContentView(content);
    }

    private void updateNotificationWarning() {
        Calls.Call call = MessageService.currentCall();
        boolean active = !ended && !isInPictureInPictureMode() && !controlsHidden() && call != null
                && call.id.equals(id) && call.connectedAt >= 0;
        boolean offerShortcut = !Settings.canDrawOverlays(this);
        notificationSettings.setText(offerShortcut ? "Sol üstte dönüş kısayolunu aç" : "Görüşme bildirimini aç");
        notificationSettings.setVisibility(active && (offerShortcut || callNotificationBlocked()) ? View.VISIBLE : View.GONE);
    }

    private boolean callNotificationBlocked() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        NotificationChannel channel = manager.getNotificationChannel(MessageService.ONGOING_CHANNEL);
        return !manager.areNotificationsEnabled() || (channel != null
                && channel.getImportance() <= NotificationManager.IMPORTANCE_MIN);
    }

    private void openCallReturnSettings() {
        if (Settings.canDrawOverlays(this)) {
            openNotificationSettings();
            return;
        }
        AlertDialog.Builder prompt = new AlertDialog.Builder(this).setTitle("Görüşmeye tek dokunuşla dön")
                .setMessage("CloseCells’in diğer uygulamaların üzerinde gösterilmesine izin ver. "
                        + "Görüşmeden ayrılınca ekranın sol üstünde küçük bir telefon düğmesi görünür.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("İzni aç", (dialog, which) -> openOverlaySettings());
        if (callNotificationBlocked()) {
            prompt.setNeutralButton("Bildirim ayarları", (dialog, which) -> openNotificationSettings());
        }
        prompt.show();
    }

    private void openOverlaySettings() {
        Intent settings = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.fromParts("package", getPackageName(), null));
        try {
            startActivity(settings);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            new FirstRunPermissions(this, getSharedPreferences("closecells", MODE_PRIVATE)).openAppSettings();
        }
    }

    private void openNotificationSettings() {
        boolean appEnabled = getSystemService(NotificationManager.class).areNotificationsEnabled();
        Intent settings = new Intent(appEnabled ? Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
                : Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
        if (appEnabled) settings.putExtra(Settings.EXTRA_CHANNEL_ID, MessageService.ONGOING_CHANNEL);
        try {
            startActivity(settings);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            new FirstRunPermissions(this, getSharedPreferences("closecells", MODE_PRIVATE)).openAppSettings();
        }
    }

    private void createShortcuts() {
        shortcut = new ImageButton(this);
        shortcut.setImageResource(R.drawable.ic_more);
        shortcut.setColorFilter(0x8CFFFFFF);
        shortcut.setScaleType(ImageButton.ScaleType.CENTER);
        shortcut.setBackground(CallControls.ripple(this, 0x33000000, 22));
        CallControls.describe(shortcut, "Görüşme kısayolları");
        shortcut.setOnClickListener(view -> openShortcuts());
        shortcut.setVisibility(View.GONE);
        FrameLayout.LayoutParams anchor = new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        anchor.leftMargin = dp(3);
        content.addView(shortcut, anchor);

        shortcutMenu = new LinearLayout(this);
        shortcutMenu.setOrientation(LinearLayout.VERTICAL);
        shortcutMenu.setPadding(dp(8), dp(4), dp(8), dp(6));
        shortcutMenu.setBackground(CallControls.surface(this, 0xEF19352F, 14));
        LinearLayout row = new LinearLayout(this);
        share = shortcutButton("Yansıt", this::requestScreenShare);
        row.addView(share, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton close = new ImageButton(this);
        close.setImageResource(R.drawable.ic_call_close);
        close.setScaleType(ImageButton.ScaleType.CENTER);
        close.setBackground(CallControls.ripple(this, Color.TRANSPARENT, 22));
        CallControls.describe(close, "Kısayolları kapat");
        close.setOnClickListener(view -> closeShortcuts());
        row.addView(close, new LinearLayout.LayoutParams(dp(44), dp(48)));
        shortcutMenu.addView(row, new LinearLayout.LayoutParams(-1, -2));
        shortcutMenu.addView(shortcutButton("Ana ekrana git", this::openPhoneHome), new LinearLayout.LayoutParams(-1, -2));
        shortcutMenu.setVisibility(View.GONE);
        FrameLayout.LayoutParams panel = new FrameLayout.LayoutParams(dp(220), -2, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        panel.leftMargin = dp(8);
        content.addView(shortcutMenu, panel);
    }

    private Button shortcutButton(String title, Runnable action) {
        Button button = new Button(this);
        button.setText(title);
        button.setTextColor(Color.WHITE);
        button.setAllCaps(false);
        button.setBackground(CallControls.ripple(this, Color.TRANSPARENT, 10));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void openShortcuts() {
        Calls.Call call = MessageService.currentCall();
        if (call == null || !call.id.equals(id) || call.connectedAt < 0) return;
        if (!call.video) {
            openPhoneHome();
            return;
        }
        shortcut.setVisibility(View.GONE);
        shortcutMenu.setVisibility(View.VISIBLE);
    }

    private boolean canMinimizeVideo(Calls.Call call) {
        return call != null && call.id.equals(id) && call.video && call.connectedAt >= 0
                && videoScreen != null && !ended && !isFinishing() && !call.screenSharing && !leavingForProjection
                && getPackageManager().hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE);
    }

    private boolean enterSmallCallWindow(Calls.Call call) {
        if (!canMinimizeVideo(call) || isInPictureInPictureMode()) return false;
        shortcut.setVisibility(View.GONE);
        videoScreen.showPictureInPicture(true);
        try {
            if (enterPictureInPictureMode(pictureInPictureParams(call))) return true;
        } catch (RuntimeException unavailable) {
            // The user or the system can disable PiP. The call remains in the service.
        }
        if (videoScreen != null) videoScreen.showPictureInPicture(false);
        closeShortcuts();
        return false;
    }

    private void updateSmallWindow(Calls.Call call) {
        if (!canMinimizeVideo(call)) {
            disableAutoEntry();
            return;
        }
        try {
            setPictureInPictureParams(pictureInPictureParams(call));
        } catch (RuntimeException unavailable) {
            android.util.Log.w("CloseCellsCalls", "Picture-in-picture unavailable", unavailable);
        }
    }

    private PictureInPictureParams pictureInPictureParams(Calls.Call call) {
        String label = screenShareLabel(call);
        PendingIntent toggle = call.screenSharing ? MessageService.screenShareStopAction(this, call.id)
                : ScreenSharePermissionActivity.pictureInPictureAction(this, call.id);
        RemoteAction shareAction = new RemoteAction(Icon.createWithResource(this, R.drawable.ic_screen_share),
                label, label, toggle);
        shareAction.setEnabled(call.screenSharing || call.stage == Calls.Stage.CONNECTED);
        PictureInPictureParams.Builder params = new PictureInPictureParams.Builder()
                .setAspectRatio(new Rational(9, 16))
                .setActions(Collections.singletonList(shareAction));
        if (Build.VERSION.SDK_INT >= 31) params.setAutoEnterEnabled(true);
        Rect bounds = new Rect();
        if (videoScreen != null && videoScreen.getGlobalVisibleRect(bounds)) params.setSourceRectHint(bounds);
        if (Build.VERSION.SDK_INT >= 33) {
            String closeLabel = "Küçük pencereyi kapat";
            params.setCloseAction(new RemoteAction(Icon.createWithResource(this, R.drawable.ic_call_close),
                    closeLabel, closeLabel, MessageService.pictureInPictureCloseAction(this, call.id)));
        }
        return params.build();
    }

    boolean isSmallCallWindow(String callId) {
        return !isFinishing() && id != null && id.equals(callId) && isInPictureInPictureMode();
    }

    void closeSmallCallWindow(String callId) {
        if (!isSmallCallWindow(callId)) return;
        finish();
    }

    void dismissForProjection(String callId) {
        if (!callId.equals(id)) return;
        leavingForProjection = true;
        disableAutoEntry();
        finishAndRemoveTask();
    }

    private boolean controlsHidden() { return videoScreen != null && videoScreen.controlsHidden(); }

    private void closeShortcuts() {
        shortcutMenu.setVisibility(View.GONE);
        Calls.Call call = MessageService.currentCall();
        boolean connected = !ended && call != null && call.id.equals(id) && call.connectedAt >= 0;
        shortcut.setVisibility(connected && !isInPictureInPictureMode() && !controlsHidden() ? View.VISIBLE : View.GONE);
    }

    private void openPhoneHome() {
        closeShortcuts();
        showPhoneHome(this);
    }

    static void showPhoneHome(Context context) {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(home);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            Toast.makeText(context, "Telefonun ana ekranı açılamadı.", Toast.LENGTH_SHORT).show();
        }
    }

    private void requestScreenShare() {
        Calls.Call call = MessageService.currentCall();
        if (call == null || !call.id.equals(id) || !call.video) return;
        if (call.screenSharing) {
            MessageService.stopScreenShare(id);
            return;
        }
        if (call.stage != Calls.Stage.CONNECTED) return;
        leavingForProjection = true;
        disableAutoEntry();
        startActivity(ScreenSharePermissionActivity.intent(this, id));
    }

    private static String screenShareLabel(Calls.Call call) {
        return call.screenSharing ? "Paylaşımı durdur" : "Yansıt";
    }

    void changed(Calls.Call call, String reason) {
        if (!call.id.equals(id) || isFinishing()) return;
        String name = getSharedPreferences("closecells", MODE_PRIVATE).getString("contact." + call.peer, "CloseCells");
        title.setText(name);
        if (call.stage == Calls.Stage.ENDED) {
            if (isInPictureInPictureMode() || (incomingScreen && !answerAttempted && call.connectedAt < 0)) finish();
            else endScreen(reason.isEmpty() ? "Arama sona erdi." : reason);
            return;
        }
        boolean incoming = call.stage == Calls.Stage.RINGING && !call.outgoing;
        String type = call.video ? "Görüntülü arama" : "Sesli arama";
        String detail;
        switch (call.stage) {
            case RINGING: detail = incoming ? "Gelen arama" : "Yanıt bekleniyor…"; break;
            case CONNECTING: detail = "Bağlanıyor…"; break;
            case RECONNECTING: detail = "Yeniden bağlanıyor…"; break;
            default: detail = "Bağlandı";
        }
        boolean connected = call.connectedAt >= 0;
        if (videoScreen != null) videoScreen.showRemoteScreen(call.remoteScreenSharing);
        updateNotificationWarning();
        boolean inSmallWindow = isInPictureInPictureMode();
        shortcut.setVisibility(connected && !inSmallWindow && !controlsHidden() && shortcutMenu.getVisibility() != View.VISIBLE
                ? View.VISIBLE : View.GONE);
        share.setEnabled(call.screenSharing || call.stage == Calls.Stage.CONNECTED);
        share.setText(screenShareLabel(call));
        if (call.video && call.media != null && call.media.eglContext() != null) {
            protectSharedWindow(call.screenSharing);
            if (videoScreen == null) createVideo(call);
            if (call.screenSharing) detail += " · Paylaşım duraklatıldı. Başka ekrana geçince devam eder.";
            else if (call.remoteScreenSharing) detail += " · Karşı taraf ekranını paylaşıyor";
            videoScreen.showCall(name, detail, call.connectedAt, connectionLabel(call));
            videoScreen.showControls(call.muted);
            updateSmallWindow(call);
            return;
        }
        status.setText(type + " · " + detail);
        updateCallDetails(call);
        boolean audioReady = !call.video && call.media != null;
        incomingControls.setVisibility(incoming ? View.VISIBLE : View.GONE);
        waitingControls.setVisibility(!incoming && !audioReady ? View.VISIBLE : View.GONE);
        finishedControls.setVisibility(View.GONE);
        audioControls.setVisibility(audioReady ? View.VISIBLE : View.GONE);
        if (audioReady) controlsChanged(call, "");
    }

    void controlsChanged(Calls.Call call, String message) {
        if (!call.id.equals(id) || isFinishing() || call.media == null) return;
        if (videoScreen != null) videoScreen.showControls(call.muted);
        else if (!call.video) {
            audioControls.showAudio(call.media.audioOutput().isSpeakerOn(), call.muted);
            audioControls.showCamera(call.stage == Calls.Stage.CONNECTED, "Görüntülü aramaya geç");
        }
        if (!message.isEmpty()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void updateCallDetails(Calls.Call call) {
        if (call.connectedAt < 0) {
            duration.stop();
            duration.setVisibility(View.GONE);
            connectionRoute.setVisibility(View.GONE);
            return;
        }
        if (duration.getBase() != call.connectedAt) duration.setBase(call.connectedAt);
        duration.setVisibility(View.VISIBLE);
        duration.start();
        connectionRoute.setText(connectionLabel(call).replace("\n", "   |   "));
        connectionRoute.setVisibility(View.VISIBLE);
    }

    private static String connectionLabel(Calls.Call call) {
        String media = switch (call.mediaRoute) {
            case P2P -> "P2P";
            case TURN -> "TURN aktarıcı";
            default -> "Belirleniyor…";
        };
        return "Medya · " + media + "\nArama kurulumu · " + (call.direct ? "P2P" : "HTTPS");
    }

    private void answer() {
        Calls.Call call = MessageService.currentCall();
        if (call == null || !call.id.equals(id) || call.outgoing || call.stage != Calls.Stage.RINGING) return;
        if (FirstRunPermissions.hasCallPermissions(this, call.video)) {
            answerAttempted = true;
            MessageService.answerCall(id);
        } else {
            new AlertDialog.Builder(this).setTitle("Arama izni gerekli")
                    .setMessage(call.video ? "Cevaplamak için mikrofon ve kamera izinlerini aç."
                            : "Cevaplamak için mikrofon iznini aç.")
                    .setNegativeButton("Kapat", null)
                    .setPositiveButton("Uygulama ayarları", (d, w) -> new FirstRunPermissions(this,
                            getSharedPreferences("closecells", MODE_PRIVATE)).openAppSettings()).show();
        }
    }

    private void hangUp() {
        if (!ended) MessageService.hangUp(id);
        finish();
    }

    private void toggleSpeaker() {
        Calls.Call call = MessageService.currentCall();
        if (call != null && call.id.equals(id) && call.media != null) call.media.audioOutput().toggleSpeaker();
    }

    private void confirmVideoCall() {
        Calls.Call call = MessageService.currentCall();
        if (call == null || !call.id.equals(id) || call.video || call.stage != Calls.Stage.CONNECTED) return;
        if (!FirstRunPermissions.hasCallPermissions(this, true)) {
            new AlertDialog.Builder(this).setTitle("Kamera izni gerekli")
                    .setMessage("Görüntülü arama başlatmak için kamera iznini aç.")
                    .setNegativeButton("Kapat", null)
                    .setPositiveButton("Uygulama ayarları", (d, w) -> new FirstRunPermissions(this,
                            getSharedPreferences("closecells", MODE_PRIVATE)).openAppSettings()).show();
            return;
        }
        new AlertDialog.Builder(this).setTitle("Görüntülü aramaya geç")
                .setMessage("Sesli arama kapanacak ve aynı kişiye görüntülü arama gönderilecek.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Görüntülü ara", (d, w) -> startVideoCall(call)).show();
    }

    private void startVideoCall(Calls.Call previous) {
        if (MessageService.currentCall() != previous || !previous.id.equals(id) || isFinishing()) return;
        if (!FirstRunPermissions.hasCallPermissions(this, true)) return;
        MessageService.hangUp(previous.id);
        String error = MessageService.dial(previous.peer, true);
        Calls.Call next = MessageService.currentCall();
        if (!error.isEmpty() || next == null) {
            endScreen(error.isEmpty() ? "Görüntülü arama başlatılamadı." : error);
            return;
        }
        Intent videoIntent = intent(this, next.id, false);
        setIntent(videoIntent);
        readIntent(videoIntent);
        refresh();
    }

    @Override public void onBackPressed() {
        if (shortcutMenu.getVisibility() == View.VISIBLE) {
            closeShortcuts();
            return;
        }
        Calls.Call call = MessageService.currentCall();
        if (ended || call == null || !call.id.equals(id)) {
            finish();
            return;
        }
        if (call.video && enterSmallCallWindow(call)) return;
        if (!moveTaskToBack(true)) openPhoneHome();
    }

    private void disableAutoEntry() {
        if (Build.VERSION.SDK_INT < 31 || !getPackageManager().hasSystemFeature(
                PackageManager.FEATURE_PICTURE_IN_PICTURE)) return;
        try {
            setPictureInPictureParams(new PictureInPictureParams.Builder().setAutoEnterEnabled(false).build());
        } catch (RuntimeException unavailable) {
            android.util.Log.w("CloseCellsCalls", "Could not reset picture-in-picture", unavailable);
        }
    }

    void protectSharedWindow(boolean sharing) {
        if (sharing) getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }

    private void endScreen(String reason) {
        ended = true;
        notificationSettings.setVisibility(View.GONE);
        disableAutoEntry();
        protectSharedWindow(false);
        closeShortcuts();
        shortcut.setVisibility(View.GONE);
        duration.stop();
        releaseVideo();
        if (title.length() == 0) title.setText("CloseCells");
        status.setText(reason);
        incomingControls.setVisibility(View.GONE);
        waitingControls.setVisibility(View.GONE);
        audioControls.setVisibility(View.GONE);
        finishedControls.setVisibility(View.VISIBLE);
    }

    private void createVideo(Calls.Call call) {
        String videoCallId = id;
        videoScreen = new VideoCallView(this, call, () -> MessageService.muteCall(videoCallId), this::hangUp,
                (local, remote, display) -> MessageService.showCallVideo(videoCallId, local, remote, display));
        videoScreen.setOnClickListener(view -> {
            if (!call.remoteScreenSharing || isInPictureInPictureMode()) return;
            videoScreen.showOverlays(controlsHidden());
            closeShortcuts();
            updateNotificationWarning();
        });
        duration.stop();
        standardScreen.setVisibility(View.GONE);
        content.addView(videoScreen, 1, new FrameLayout.LayoutParams(-1, -1));
        videoScreen.showRemoteScreen(call.remoteScreenSharing);
        videoScreen.showPictureInPicture(isInPictureInPictureMode());
        videoScreen.bindVideo();
    }

    private void releaseVideo() {
        VideoCallView previous = videoScreen;
        if (previous == null) return;
        videoScreen = null;
        try {
            MessageService.showCallVideo(id, null, null, null);
        } finally {
            try {
                previous.release();
            } finally {
                content.removeView(previous);
                standardScreen.setVisibility(View.VISIBLE);
            }
        }
    }

    private TextView label(float size) {
        TextView label = new TextView(this);
        label.setTextSize(size);
        label.setTextColor(Color.WHITE);
        label.setGravity(Gravity.CENTER);
        return label;
    }

    private LinearLayout addActionRow(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, dp(18), 0, dp(18));
        row.setVisibility(View.GONE);
        parent.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return row;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
