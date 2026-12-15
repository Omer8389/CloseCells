package com.closecells.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import org.webrtc.PeerConnection;

import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class MessageService extends Service {
    private static final String TAG = "CloseCellsCalls";
    private static final String STOP = "com.closecells.app.STOP_INTERNET_SERVICE";
    static final String OPEN_CHAT = "com.closecells.app.OPEN_CHAT";
    static final String PERSON = "person";
    private static final String END_CALL = "com.closecells.app.END_CALL";
    private static final String STOP_SCREEN_SHARE = "com.closecells.app.STOP_SCREEN_SHARE";
    private static final String CLOSE_SMALL_CALL_WINDOW = "com.closecells.app.CLOSE_SMALL_CALL_WINDOW";
    static final String RING_CHANNEL = "closecells-incoming-calls";
    private static final int CALL_ID = 182;
    private static final int MISSED_CALL_ID = 183;
    private static final int ONGOING_CALL_ID = 184;
    static final String ONGOING_CHANNEL = "closecells-ongoing-calls";
    private static final String MISSED_CALL_CHANNEL = "closecells-missed-calls";
    private static final String SERVICE_CHANNEL = "closecells-internet-service";
    private static final String MESSAGE_CHANNEL = "closecells-new-messages";
    private static final int SERVICE_ID = 180;
    private static final int UNREAD_ID = 181;
    private static final String UNREAD = "unread.";
    private static final String LAST_UNREAD = "unread-time.";
    static final String OUTBOX = "outbox.";
    private static MessageService running;
    private final Runnable directPoll = this::attemptDirect;
    private final Map<String, DirectDelivery> attempts = new HashMap<>();
    private final Map<String, SignalFrame> signalQueue = new LinkedHashMap<>();
    private final Map<String, String> peerStatus = new LinkedHashMap<>();
    private PeerTransport peers;
    private ManualConnections manual;
    private String manualStatus = "";
    private AttachmentTransfer attachments;
    private Calls calls;
    private ProfileSync profiles;
    private CallActivity callScreen;
    private CallReturnShortcut callReturnShortcut;
    private Calls.Call foregroundCall;
    private boolean foregroundStarted;
    private int captureTypes;
    private final Map<String, SignalFrame> attachmentQueue = new LinkedHashMap<>();
    private long attachmentTraffic;
    private Network defaultNetwork;
    private boolean directUnavailable;
    private boolean usedRelay;
    private final Runnable relayPoll = this::pollRelay;
    private final Runnable gameChatExpiry = this::purgeGameChat;
    private final java.util.concurrent.ExecutorService relayWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.LinkedHashMap<String, JSONObject> relayReceived = new java.util.LinkedHashMap<>();
    private boolean relayBusy;
    private boolean relaySynchronized;
    private boolean relayRefreshRequested;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private int relayOffset;
    private int groupOffset;
    private final Map<String, Long> groupAccepted = new HashMap<>();
    private boolean checkWaitingGroups = true;
    private static Observer observer;

    interface Observer {
        void messageArrived(String person);
        void routeChanged(String person);
        void profileChanged(String person);
        void connectionModeChanged();
        boolean isChatVisible(String person);
        void incomingCall(String id);
        void activeCallChanged();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private PowerManager.WakeLock wake;
    private SharedPreferences state;
    private NotificationManager notifications;

    static void attach(Observer next) {
        observer = next;
    }

    static void detach(Observer previous) {
        if (observer == previous) observer = null;
    }

    static String directStatus(String person) {
        return running == null ? "" : running.peerStatus.getOrDefault(person, "");
    }

    private void updatePeerStatus(String person, String status) {
        if (peerStatus.size() >= 50 && !peerStatus.containsKey(person)) {
            peerStatus.remove(peerStatus.keySet().iterator().next());
        }
        if (!status.equals(peerStatus.put(person, status)) && observer != null) observer.routeChanged(person);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = this;
        state = getSharedPreferences("closecells", MODE_PRIVATE);
        InternetRelay.restoreHybridAfterDisconnect(state, false);
        purgeGameChat();
        attachments = new AttachmentTransfer(this, state, main, new AttachmentTransfer.Route() {
            @Override public boolean direct(String person, String frame) {
                if (AttachmentWire.largeVideoFrame(frame)) {
                    return InternetRelay.p2pOnly(state) && hasManualChannel(person)
                            && manual.transport.sendExisting(person, frame);
                }
                return sendDirect(person, frame);
            }

            @Override public void relay(String person, String frame) {
                if (AttachmentWire.largeVideoFrame(frame)
                        || !InternetRelay.canSync(state) || attachmentQueue.size() >= 96) return;
                String key = java.util.UUID.randomUUID().toString();
                attachmentQueue.put(key, new SignalFrame(person, frame, SystemClock.elapsedRealtime() + 30_000));
                requestRelay();
            }

            @Override public void directProgress(String id) {
                DirectDelivery attempt = attempts.get(id);
                if (attempt != null) attempt.progress(SystemClock.elapsedRealtime());
            }

            @Override public boolean videoConnected(String person) {
                return InternetRelay.p2pOnly(state) && hasManualChannel(person);
            }

            @Override public void videoStatus(String person, String detail) {
                updatePeerStatus(person, detail);
            }

            @Override public boolean finish(String frame, String person, String id, boolean direct) {
                return consume(frame, person, id, direct);
            }
        });
        notifications = getSystemService(NotificationManager.class);
        callReturnShortcut = new CallReturnShortcut(this);
        NotificationChannel connection = new NotificationChannel(
                SERVICE_CHANNEL, "İnternet bağlantısı", NotificationManager.IMPORTANCE_LOW);
        connection.setShowBadge(false);
        notifications.createNotificationChannel(connection);
        NotificationChannel messages = new NotificationChannel(
                MESSAGE_CHANNEL, "Yeni mesajlar", NotificationManager.IMPORTANCE_DEFAULT);
        messages.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        messages.setShowBadge(true);
        notifications.createNotificationChannel(messages);
        NotificationChannel ringing = new NotificationChannel(
                RING_CHANNEL, "Gelen aramalar", NotificationManager.IMPORTANCE_HIGH);
        ringing.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build());
        ringing.enableVibration(true);
        ringing.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        ringing.setShowBadge(false);
        notifications.createNotificationChannel(ringing);
        NotificationChannel ongoing = new NotificationChannel(
                ONGOING_CHANNEL, "Devam eden görüşmeler", NotificationManager.IMPORTANCE_DEFAULT);
        ongoing.setSound(null, null);
        ongoing.enableVibration(false);
        ongoing.setShowBadge(false);
        ongoing.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        notifications.createNotificationChannel(ongoing);
        NotificationChannel missed = new NotificationChannel(
                MISSED_CALL_CHANNEL, "Cevapsız aramalar", NotificationManager.IMPORTANCE_DEFAULT);
        missed.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        missed.setShowBadge(false);
        notifications.createNotificationChannel(missed);
        calls = new Calls(this, main, new Calls.Route() {
            @Override public boolean signal(String peer, List<String> frames, boolean direct) {
                return queueSignal(peer, frames, direct);
            }
            @Override public void prepareCapture(Calls.Call call) { startCallForeground(call); }
            @Override public void releaseCapture() { clearCaptureTypes(); }
            @Override public void screenCapture(boolean active) { updateScreenSharingType(active); }
            @Override public PeerConnection.IceServer turnServer() { return CallSettings.server(state); }
            @Override public void changed(Calls.Call call, String reason) { callChanged(call, reason); }
            @Override public void controlsChanged(Calls.Call call, String message) {
                if (callScreen != null) callScreen.controlsChanged(call, message);
            }
        });
        profiles = new ProfileSync(this, state, main, new ProfileSync.Route() {
            @Override public boolean signal(String peer, String value) {
                return queueSignal(peer, java.util.Collections.singletonList(value), hasManualChannel(peer));
            }
            @Override public boolean available(String peer) {
                return hasManualChannel(peer) || InternetRelay.canSync(state);
            }
            @Override public boolean largeVideoAvailable(String peer) {
                return InternetRelay.p2pOnly(state) && hasManualChannel(peer);
            }
        });
        watchDefaultNetwork();
    }

    private void watchDefaultNetwork() {
        connectivity = getSystemService(ConnectivityManager.class);
        if (connectivity == null) return;
        defaultNetwork = connectivity.getActiveNetwork();
        ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { networkChanged(); }
            @Override public void onLost(Network network) { networkChanged(); }
            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities capabilities) {
                networkChanged();
            }
            @Override public void onLinkPropertiesChanged(Network network, LinkProperties properties) {
                networkChanged();
            }
        };
        try {
            connectivity.registerDefaultNetworkCallback(callback);
            networkCallback = callback;
        } catch (RuntimeException unavailable) {
            // Periodic relay polling still works if callbacks are unavailable.
        }
    }

    private void networkChanged() {
        main.post(() -> {
            if (running != this) return;
            Network active = connectivity.getActiveNetwork();
            if (!java.util.Objects.equals(defaultNetwork, active)) {
                defaultNetwork = active;
                relaySynchronized = false;
                if (observer != null) observer.connectionModeChanged();
                signalQueue.values().removeIf(signal -> !signal.call);
                if (peers != null) peers.reset();
                if (manual != null) manual.transport.defaultNetworkChanged(active);
            }
            sendQueued();
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction()) && calls.current() == null) {
            state.edit().putBoolean(BackgroundStartReceiver.USER_STOPPED, true).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (!foregroundStarted) {
            updateForeground();
            foregroundStarted = true;
        }
        if (intent != null && END_CALL.equals(intent.getAction())) {
            calls.hangUp(intent.getStringExtra(CallActivity.ID));
        }
        if (intent != null && STOP_SCREEN_SHARE.equals(intent.getAction())) {
            calls.stopScreenShare(intent.getStringExtra(CallActivity.ID));
        }
        if (intent != null && CLOSE_SMALL_CALL_WINDOW.equals(intent.getAction()) && callScreen != null) {
            callScreen.closeSmallCallWindow(intent.getStringExtra(CallActivity.ID));
        }
        refreshUnread(false);
        acquireWakeLock();
        sendQueued();
        return START_STICKY;
    }

    private void updateForeground() {
        int id = foregroundCall == null ? SERVICE_ID : ONGOING_CALL_ID;
        Notification notification = foregroundCall == null ? serviceNotification() : ongoingNotification(foregroundCall);
        if (Build.VERSION.SDK_INT >= 29) {
            int base = Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING : 0;
            startForeground(id, notification, base | captureTypes);
        } else {
            startForeground(id, notification);
        }
    }

    private void startCallForeground(Calls.Call call) {
        foregroundCall = call;
        if (Build.VERSION.SDK_INT >= 30) {
            captureTypes = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    | (call.video ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA : 0);
        }
        try {
            updateForeground();
        } catch (RuntimeException failure) {
            foregroundCall = null;
            captureTypes = 0;
            throw failure;
        }
    }

    private void updateScreenSharingType(boolean active) {
        if (Build.VERSION.SDK_INT < 29) return;
        int projection = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        changeCaptureTypes(active ? captureTypes | projection : captureTypes & ~projection);
    }

    private void changeCaptureTypes(int types) {
        if (types == captureTypes) return;
        int previous = captureTypes;
        captureTypes = types;
        try {
            updateForeground();
        } catch (RuntimeException failure) {
            captureTypes = previous;
            throw failure;
        }
    }

    private void clearCaptureTypes() {
        if (foregroundCall == null) return;
        foregroundCall = null;
        captureTypes = 0;
        if (running == this) {
            try {
                updateForeground();
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not reset call service types", failure);
            }
        }
    }

    static String dial(String peer, boolean video) {
        if (running == null || !running.foregroundStarted) return "Bağlantı hazırlanıyor. Biraz sonra tekrar dene.";
        if (running.calls.current() != null) return "";
        boolean direct = InternetRelay.p2pOnly(running.state);
        if (direct && !running.hasManualChannel(peer)) return "Önce bu kişiyle P2P bağlantısı kur.";
        if (!direct && !InternetRelay.canSync(running.state)) return "Arama için internet aktarımını etkinleştir.";
        try {
            Calls.Call call = running.calls.dial(peer, video, direct);
            return call == null ? "Arama isteği gönderilemedi. Bağlantıyı kontrol et." : "";
        } catch (SecurityException denied) {
            Log.w(TAG, "System blocked call service start", denied);
            return "Android arama hizmetini başlatmayı engelledi. CloseCells açıkken tekrar dene.";
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not start outgoing call", failure);
            return "Arama hizmeti başlatılamadı. Tekrar dene.";
        }
    }

    static Calls.Call currentCall() {
        return running == null ? null : running.calls.current();
    }

    static void attachCallScreen(CallActivity activity) {
        if (running == null) return;
        running.callScreen = activity;
        running.updateCallReturnShortcut();
        Calls.Call call = currentCall();
        if (call != null && call.screenSharing && call.media != null) call.media.pauseDisplay(true);
    }

    static void detachCallScreen(CallActivity activity, String id) {
        if (running == null || running.callScreen != activity) return;
        running.calls.showVideo(id, null, null, null);
        running.callScreen = null;
        Calls.Call call = currentCall();
        if (call != null && call.id.equals(id) && call.screenSharing && call.media != null) {
            call.media.pauseDisplay(false);
        }
        refreshCallNotification(id);
        running.updateCallReturnShortcut();
    }

    static void callScreenModeChanged(CallActivity activity) {
        if (running != null && running.callScreen == activity) running.updateCallReturnShortcut();
    }

    private void updateCallReturnShortcut() {
        boolean fullCallScreenVisible = callScreen != null && !callScreen.isInPictureInPictureMode();
        callReturnShortcut.update(calls.current(), fullCallScreenVisible);
    }

    static void refreshCallNotification(String id) {
        Calls.Call call = currentCall();
        if (call == null || call != running.foregroundCall || !call.id.equals(id)
                || call.stage == Calls.Stage.ENDED || !running.notifications.areNotificationsEnabled()) return;
        try {
            running.notifications.notify(ONGOING_CALL_ID, running.ongoingNotification(call));
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not refresh ongoing call", failure);
        }
    }

    static void showCallVideo(String id, org.webrtc.VideoSink local, org.webrtc.VideoSink remote,
                              org.webrtc.VideoSink display) {
        if (running != null) running.calls.showVideo(id, local, remote, display);
    }

    static void answerCall(String id) {
        if (running != null) running.calls.answer(id);
    }

    static void hangUp(String id) {
        if (running != null) running.calls.hangUp(id);
    }

    static void muteCall(String id) {
        if (running != null) running.calls.mute(id);
    }

    static boolean startScreenShare(String id, Intent permission) {
        Calls.Call call = currentCall();
        if (call == null || !call.id.equals(id) || call.screenSharing) return false;
        if (running.callScreen != null && !running.callScreen.isFinishing()) return false;
        running.callReturnShortcut.hide();
        boolean started = running.calls.startScreenShare(id, permission);
        if (!started) running.updateCallReturnShortcut();
        return started;
    }

    static void stopScreenShare(String id) {
        if (running != null) running.calls.stopScreenShare(id);
    }

    static boolean prepareScreenShare(String id, boolean fromPip) {
        if (running == null) return false;
        CallActivity screen = running.callScreen;
        if (fromPip && (screen == null || !screen.isSmallCallWindow(id))) return false;
        if (screen != null) screen.dismissForProjection(id);
        return true;
    }

    static PendingIntent screenShareStopAction(Context context, String id) {
        return callServiceAction(context, STOP_SCREEN_SHARE, id);
    }

    static PendingIntent pictureInPictureCloseAction(Context context, String id) {
        return callServiceAction(context, CLOSE_SMALL_CALL_WINDOW, id);
    }

    private static PendingIntent callServiceAction(Context context, String action, String id) {
        Intent intent = new Intent(context, MessageService.class).setAction(action)
                .setData(Uri.fromParts("closecells-call", id, null)).putExtra(CallActivity.ID, id);
        return PendingIntent.getService(context, 0, intent, PendingIntent.FLAG_IMMUTABLE);
    }

    private void callChanged(Calls.Call call, String reason) {
        boolean ringing = call.stage == Calls.Stage.RINGING && !call.outgoing;
        try {
            if (call.stage == Calls.Stage.ENDED) {
                notifications.cancel(CALL_ID);
                if (call.missed) postMissedCallNotification(call);
            } else if (ringing) {
                postIncomingNotification(call);
            } else if (foregroundCall == call) {
                notifications.cancel(CALL_ID);
                notifications.notify(ONGOING_CALL_ID, ongoingNotification(call));
            }
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not update call notification", failure);
        }
        if (ringing && observer != null) observer.incomingCall(call.id);
        if (observer != null) observer.activeCallChanged();
        if (callScreen != null) callScreen.changed(call, reason);
        updateCallReturnShortcut();
    }

    private void postMissedCallNotification(Calls.Call call) {
        if (!notifications.areNotificationsEnabled()) return;
        String type = call.video ? "görüntülü arama" : "sesli arama";
        String title = "Cevapsız " + type;
        String name = state.getString("contact." + call.peer, "CloseCells");
        String detail = call.outgoing ? name + " aramana cevap vermedi." : name;
        String category = Build.VERSION.SDK_INT >= 31 ? Notification.CATEGORY_MISSED_CALL : Notification.CATEGORY_CALL;
        Notification publicVersion = new Notification.Builder(this, MISSED_CALL_CHANNEL)
                .setSmallIcon(R.drawable.ic_message_notification).setContentTitle(title)
                .setCategory(category).build();
        Notification missed = new Notification.Builder(this, MISSED_CALL_CHANNEL)
                .setSmallIcon(R.drawable.ic_message_notification).setContentTitle(title).setContentText(detail)
                .setCategory(category)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(publicVersion)
                .setContentIntent(openChat(call.peer)).setAutoCancel(true).setOnlyAlertOnce(true).build();
        notifications.notify(call.id, MISSED_CALL_ID, missed);
    }

    private PendingIntent showCall(Calls.Call call) {
        Intent returnToCall = CallActivity.intent(this, call.id, false)
                .setData(Uri.fromParts("closecells-call", call.id, null))
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this, call.id.hashCode(), returnToCall,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification ongoingNotification(Calls.Call call) {
        String name = state.getString("contact." + call.peer, "CloseCells");
        if (name == null || name.trim().isEmpty()) name = "CloseCells";
        String label = call.screenSharing ? "Ekran paylaşımı açık"
                : call.remoteScreenSharing ? "Ekran paylaşımını izliyorsun"
                : call.video ? "Görüntülü görüşme" : "Sesli görüşme";
        if (call.stage == Calls.Stage.RECONNECTING) label = "Yeniden bağlanıyor…";
        else if (call.connectedAt < 0) label = "Arama bağlanıyor…";
        PendingIntent show = showCall(call);
        PendingIntent end = callServiceAction(this, END_CALL, call.id);
        Notification.Builder builder = new Notification.Builder(this, ONGOING_CHANNEL)
                .setSmallIcon(R.drawable.ic_call_active).setColor(0xFF136B50)
                .setSubText("CloseCells · Görüşmeye dön").setAutoCancel(false)
                .setContentTitle(name).setContentText(label).setContentIntent(show)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_CALL).setOngoing(true);
        if (call.connectedAt >= 0) {
            long elapsed = SystemClock.elapsedRealtime() - call.connectedAt;
            builder.setWhen(System.currentTimeMillis() - elapsed).setUsesChronometer(true).setShowWhen(true);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            android.app.Person person = new android.app.Person.Builder().setName(name).setImportant(true).build();
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    .setStyle(Notification.CallStyle.forOngoingCall(person, end).setIsVideo(call.video));
        } else {
            builder.addAction(new Notification.Action.Builder(null, "Aramayı bitir", end).build());
        }
        builder.addAction(new Notification.Action.Builder(null, "Görüşmeye dön", show).build());
        if (call.screenSharing) {
            builder.addAction(new Notification.Action.Builder(null, "Paylaşımı durdur",
                    screenShareStopAction(this, call.id)).build());
        }
        return builder.build();
    }

    private void postIncomingNotification(Calls.Call call) {
        if (!notifications.areNotificationsEnabled()) return;
        String name = state.getString("contact." + call.peer, "CloseCells");
        String label = call.video ? "Görüntülü arama" : "Sesli arama";
        int request = call.id.hashCode();
        PendingIntent show = showCall(call);
        PendingIntent answer = PendingIntent.getActivity(this, request, CallActivity.intent(this, call.id, true),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        PendingIntent incoming = PendingIntent.getActivity(this, request, CallActivity.incomingIntent(this, call.id),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification.Action endAction = new Notification.Action.Builder(null, "Reddet",
                callServiceAction(this, END_CALL, call.id)).build();
        Notification.Action answerAction = new Notification.Action.Builder(null, "Cevapla", answer).build();
        Notification publicVersion = new Notification.Builder(this, RING_CHANNEL)
                .setSmallIcon(R.drawable.ic_message_notification).setCategory(Notification.CATEGORY_CALL)
                .setContentTitle("CloseCells").setContentText("Gelen " + label)
                .setContentIntent(show).addAction(endAction).addAction(answerAction).build();
        Notification.Builder builder = new Notification.Builder(this, RING_CHANNEL)
                .setSmallIcon(R.drawable.ic_message_notification)
                .setContentTitle(name).setContentText(label).setContentIntent(show)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_CALL).setTimeoutAfter(Calls.RING_MS)
                .setFullScreenIntent(incoming, true).setPublicVersion(publicVersion)
                .addAction(endAction).addAction(answerAction);
        try {
            notifications.notify(CALL_ID, builder.build());
        } catch (SecurityException | IllegalArgumentException restricted) {
            Log.w(TAG, "Full-screen call notification rejected; posting standard call notification", restricted);
            notifications.notify(CALL_ID, builder.setFullScreenIntent(null, false).build());
        }
    }

    private void acquireWakeLock() {
        try {
            if (wake == null) {
                PowerManager power = getSystemService(PowerManager.class);
                if (power == null) return;
                wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CloseCells:communication");
                wake.setReferenceCounted(false);
            }
            if (!wake.isHeld()) wake.acquire();
        } catch (RuntimeException unavailable) {
            // Foreground service and polling can still operate while awake.
        }
    }

    static void gameChatChanged() {
        if (running != null) running.purgeGameChat();
    }

    private void purgeGameChat() {
        main.removeCallbacks(gameChatExpiry);
        long now = System.currentTimeMillis();
        long deadline = GameStore.purgeExpiredChat(state, now);
        if (deadline != Long.MAX_VALUE) main.postDelayed(gameChatExpiry, deadline - now);
    }

    static void sendQueued() {
        if (running == null) return;
        running.scheduleDirect();
        requestRelay();
    }

    private void scheduleDirect() {
        main.removeCallbacks(directPoll);
        main.post(directPoll);
    }

    static void requestRelay() {
        if (running == null) return;
        running.main.removeCallbacks(running.relayPoll);
        running.main.post(running.relayPoll);
    }

    private JSONObject relayPacket(String to, String id, String frame) throws JSONException {
        return new JSONObject().put("to", to).put("id", id).put("frame", frame);
    }

    private void addGroupPackets(JSONArray outgoing, int limit, SharedPreferences.Editor expired, long now)
            throws JSONException {
        List<String> pending = new java.util.ArrayList<>();
        Map<String, ?> all = state.getAll();
        groupAccepted.keySet().removeIf(key -> !all.containsKey(key));
        for (var item : all.entrySet()) {
            String key = item.getKey();
            if (key.startsWith(GroupChat.OUTBOX) && item.getValue() instanceof String) pending.add(key);
            if (key.startsWith("seen.group.") && item.getValue() instanceof Long
                    && (Long) item.getValue() <= now - MessageLink.LIFETIME) expired.remove(key);
        }
        java.util.Collections.sort(pending);
        int checked = 0;
        Map<String, GroupChat.Room> rooms = new HashMap<>();
        while (checked < pending.size() && outgoing.length() < limit) {
            String key = pending.get(Math.floorMod(groupOffset++, pending.size()));
            checked++;
            if (groupAccepted.getOrDefault(key, 0L) > now) continue;
            String[] fields = ((String) all.get(key)).split("\n", 3);
            try {
                if (fields.length != 3) throw new IOException();
                MessageLink link = MessageLink.read(fields[2], now);
                GroupChat.Room room = rooms.computeIfAbsent(fields[0], id -> GroupChat.get(state, id));
                if (!link.group || room == null || !room.members().containsKey(link.recipient)) throw new IOException();
                if (InternetRelay.origin(state).equals(room.origin())) {
                    outgoing.put(relayPacket(link.recipient, link.id, fields[2]));
                }
            } catch (IOException | IllegalArgumentException invalid) {
                expired.remove(key);
            }
        }
    }

    private void pollRelay() {
        String origin = InternetRelay.origin(state);
        String access = state.getString(InternetRelay.ACCESS_KEY, "");
        if (!InternetRelay.enabled(state)) {
            relaySynchronized = false;
            signalQueue.clear();
            calls.closeRelayCall();
            attachmentQueue.clear();
            if (peers != null) peers.pauseSignaling();
            return;
        }
        if (relayBusy) {
            relayRefreshRequested = true;
            return;
        }
        relayRefreshRequested = false;
        if (!InternetRelay.canSync(state)) {
            checkRelay(origin);
            return;
        }
        try {
            long now = System.currentTimeMillis();
            JSONArray outgoing = new JSONArray();
            JSONArray received = new JSONArray();
            java.util.ArrayList<String> sentReceivedKeys = new java.util.ArrayList<>();
            java.util.HashMap<String, String> sentAcks = new java.util.HashMap<>();
            java.util.ArrayList<String> messages = new java.util.ArrayList<>();
            Set<String> sentSignals = new HashSet<>();
            SharedPreferences.Editor expired = state.edit();
            for (java.util.Map.Entry<String, ?> entry : state.getAll().entrySet()) {
                String key = entry.getKey();
                if (!(entry.getValue() instanceof String)) continue;
                String packed = (String) entry.getValue();
                if (key.startsWith(InternetRelay.ACK_PREFIX) && outgoing.length() < 10) {
                    int split = packed.indexOf('\n');
                    if (split < 0) { expired.remove(key); continue; }
                    String id = key.substring(InternetRelay.ACK_PREFIX.length());
                    String to = packed.substring(0, split);
                    int endTime = packed.indexOf('\n', split + 1);
                    if (endTime < 0) { expired.remove(key); continue; }
                    long createdAt;
                    try { createdAt = Long.parseLong(packed.substring(split + 1, endTime)); }
                    catch (NumberFormatException invalid) { expired.remove(key); continue; }
                    if (createdAt <= now - MessageLink.LIFETIME || (!state.contains("contact." + to)
                            && GroupChat.member(state, to) == null)) {
                        expired.remove(key);
                        continue;
                    }
                    outgoing.put(relayPacket(to, id, packed.substring(endTime + 1)));
                    sentAcks.put(to + ":" + id, packed);
                } else if (key.startsWith(OUTBOX)) {
                    messages.add(packed);
                }
            }
            long elapsed = SystemClock.elapsedRealtime();
            signalQueue.values().removeIf(signal -> signal.expires <= elapsed
                    || !state.contains("contact." + signal.to));
            for (Map.Entry<String, SignalFrame> entry : signalQueue.entrySet()) {
                if (outgoing.length() >= 14) break;
                SignalFrame signal = entry.getValue();
                outgoing.put(relayPacket(signal.to, entry.getKey(), signal.frame));
                sentSignals.add(entry.getKey());
            }
            java.util.Collections.sort(messages);
            int checked = 0;
            attachmentQueue.values().removeIf(frame -> frame.expires <= elapsed
                    || !state.contains("contact." + frame.to));
            int messageSlots = attachmentQueue.isEmpty() ? 20 : Math.max(outgoing.length() + 2, 8);
            if (GroupChat.available(state, origin)) {
                addGroupPackets(outgoing, Math.min(outgoing.length() + 12, messageSlots), expired, now);
            }
            while (checked < messages.size() && outgoing.length() < messageSlots) {
                String frame = messages.get(Math.floorMod(relayOffset, messages.size()));
                relayOffset++;
                checked++;
                try {
                    MessageLink link = MessageLink.read(frame, now);
                    DirectDelivery attempt = attempts.get(link.id);
                    if (!link.p2pVideo && !GameStore.outgoingChatExpired(state, link.id, now)
                            && state.contains("contact." + link.recipient)
                            && (directUnavailable || (attempt != null && attempt.usesRelay()))) {
                        outgoing.put(relayPacket(link.recipient, link.id, frame));
                    }
                } catch (IOException | IllegalArgumentException ignored) { }
            }
            for (Map.Entry<String, SignalFrame> entry : attachmentQueue.entrySet()) {
                if (outgoing.length() >= 20) break;
                SignalFrame fileFrame = entry.getValue();
                outgoing.put(relayPacket(fileFrame.to, entry.getKey(), fileFrame.frame));
                sentSignals.add(entry.getKey());
            }
            expired.apply();
            for (java.util.Map.Entry<String, JSONObject> entry : relayReceived.entrySet()) {
                if (received.length() == 20) break;
                received.put(entry.getValue());
                sentReceivedKeys.add(entry.getKey());
            }
            JSONObject payload = new JSONObject().put("time", now).put("nonce", java.util.UUID.randomUUID().toString())
                    .put("outgoing", outgoing).put("received", received).put("phoneDirectory", true);
            relayBusy = true;
            relayWorker.execute(() -> {
                JSONObject reply = null;
                String failure = "";
                boolean registrationExpired = false;
                try {
                    if (InternetRelay.enabled(state)) reply = InternetRelay.exchange(connectivity, origin, access, payload);
                } catch (IOException | GeneralSecurityException | JSONException | SecurityException error) {
                    failure = InternetRelay.explain(error);
                    registrationExpired = access.isEmpty() && InternetRelay.requiresRegistration(error);
                }
                JSONObject result = reply;
                String status = failure;
                boolean mustRegister = registrationExpired;
                main.post(() -> finishRelay(origin, access, result, status, mustRegister,
                        sentReceivedKeys, sentAcks, sentSignals));
            });
        } catch (JSONException failure) {
            main.postDelayed(relayPoll, 10_000);
        }
    }

    private void checkRelay(String origin) {
        relayBusy = true;
        relayWorker.execute(() -> {
            String failure = "";
            try {
                if (InternetRelay.enabled(state)) InternetRelay.checkConnection(connectivity, origin);
            } catch (IOException | JSONException | SecurityException error) { failure = InternetRelay.explain(error); }
            String status = failure;
            main.post(() -> {
                if (running != this) return;
                relayBusy = false;
                if (!InternetRelay.enabled(state)) return;
                if (!origin.equals(InternetRelay.origin(state)) || InternetRelay.canSync(state)) {
                    sendQueued();
                    return;
                }
                SharedPreferences.Editor editor = state.edit();
                if (status.isEmpty()) {
                    editor.remove(InternetRelay.ERROR_KEY).putLong(InternetRelay.LAST_SUCCESS_KEY, System.currentTimeMillis());
                } else {
                    editor.putString(InternetRelay.ERROR_KEY, status);
                }
                editor.apply();
                main.removeCallbacks(relayPoll);
                main.postDelayed(relayPoll, 30_000);
            });
        });
    }

    private void finishRelay(String origin, String access, JSONObject result, String failure, boolean mustRegister,
            java.util.ArrayList<String> sentReceived, java.util.HashMap<String, String> sentAcks,
            Set<String> sentSignals) {
        if (running != this) return;
        relayBusy = false;
        if (!InternetRelay.enabled(state) || !origin.equals(InternetRelay.origin(state))
                || !access.equals(state.getString(InternetRelay.ACCESS_KEY, ""))) {
            relayReceived.clear();
            requestRelay();
            return;
        }
        relaySynchronized = result != null;
        if (observer != null) observer.connectionModeChanged();
        if (mustRegister) {
            state.edit().remove(PhoneDirectory.REGISTERED_ORIGIN).remove(InternetRelay.ERROR_KEY).apply();
            sendQueued();
            return;
        }
        if (result == null && !failure.isEmpty()) state.edit().putString(InternetRelay.ERROR_KEY, failure).apply();
        if (result != null) {
            for (String key : sentReceived) relayReceived.remove(key);
            SharedPreferences.Editor confirmed = state.edit();
            JSONArray accepted = result.optJSONArray("accepted");
            for (int index = 0; accepted != null && index < accepted.length(); index++) {
                JSONObject item = accepted.optJSONObject(index);
                if (item == null) continue;
                String id = item.optString("id");
                String to = item.optString("to");
                String groupKey = GroupChat.packetKey(id, to);
                if (state.contains(groupKey)) groupAccepted.put(groupKey, System.currentTimeMillis() + 45_000);
                SignalFrame signal = signalQueue.get(id);
                if (sentSignals.contains(id) && signal != null && to.equals(signal.to)) signalQueue.remove(id);
                SignalFrame fileFrame = attachmentQueue.get(id);
                if (sentSignals.contains(id) && fileFrame != null && to.equals(fileFrame.to)) attachmentQueue.remove(id);
                String saved = sentAcks.get(to + ":" + id);
                String key = InternetRelay.ACK_PREFIX + id;
                if (saved != null && saved.equals(state.getString(key, ""))) confirmed.remove(key);
            }
            confirmed.putLong(InternetRelay.LAST_SUCCESS_KEY, System.currentTimeMillis())
                    .remove(InternetRelay.ERROR_KEY).apply();
            JSONArray inbox = result.optJSONArray("inbox");
            for (int index = 0; inbox != null && index < inbox.length(); index++) {
                JSONObject incoming = inbox.optJSONObject(index);
                if (incoming == null) continue;
                String from = incoming.optString("from");
                String id = incoming.optString("id");
                String frame = incoming.optString("frame");
                if (!from.matches("[A-Za-z0-9_-]{43}") || !id.matches("[0-9a-f-]{36}")) continue;
                if (consume(frame, from, id, false, incoming.optJSONObject("phoneContact"))) {
                    try {
                        relayReceived.put(from + ":" + id, new JSONObject().put("from", from).put("id", id));
                    } catch (JSONException ignored) { }
                }
            }
            if (checkWaitingGroups) retryWaitingGroups(origin);
        }
        main.removeCallbacks(relayPoll);
        if (relayRefreshRequested) main.post(relayPoll);
        else if (result == null) main.postDelayed(relayPoll, 12_000);
        else {
            boolean negotiating = calls.negotiating() || (peers != null && peers.isNegotiating())
                    || attempts.values().stream().anyMatch(attempt -> !attempt.usesRelay());
            boolean transferring = !attachmentQueue.isEmpty() || attachments.active()
                    || SystemClock.elapsedRealtime() < attachmentTraffic;
            main.postDelayed(relayPoll, negotiating || transferring || !signalQueue.isEmpty() ? 1200 : 6_000);
        }
    }

    private PeerTransport transport() {
        if (peers == null && !directUnavailable) {
            try {
                peers = createTransport(false);
            } catch (IOException | GeneralSecurityException | RuntimeException | LinkageError unavailable) {
                directUnavailable = true;
                requestRelay();
            }
        }
        return peers;
    }

    private PeerTransport createTransport(boolean manualMode) throws IOException, GeneralSecurityException {
        String self = PairingLink.fingerprint(DeviceKeys.identity().getPublic());
        return new PeerTransport(this, main, self, new PeerTransport.Listener() {
            @Override public boolean signal(String peer, List<String> parts) {
                return queueSignal(peer, parts, false);
            }

            @Override public void received(String peer, String frame) {
                if (manualMode && !AttachmentWire.largeVideoFrame(frame)) reconcileManualConnections();
                if (manualMode || !InternetRelay.p2pOnly(state)) consume(frame, peer, null, true);
            }

            @Override public void status(String peer, String status) {
                if (manualMode) manualStatus = status;
                if (state.contains("contact." + peer)) updatePeerStatus(peer, status);
                if (manualMode && observer != null) observer.connectionModeChanged();
            }

            @Override public void changed() {
                if (running != MessageService.this) return;
                if (manualMode) reconcileManualConnections();
                else scheduleDirect();
            }
        }, manualMode);
    }

    private void reconcileManualConnections() {
        if (manual == null) return;
        List<String> connected = manual.acceptConnected();
        boolean resumedHttps = InternetRelay.restoreHybridAfterDisconnect(state,
                manual.transport.anyEstablishedDataChannel());
        if (!connected.isEmpty() || resumedHttps) {
            profiles.refresh();
            main.removeCallbacks(relayPoll);
            pollRelay();
            for (String peer : connected) updatePeerStatus(peer, "P2P bağlı");
        }
        Calls.Call call = calls.current();
        if (call != null && call.direct && !hasManualChannel(call.peer)) calls.lostDirectConnection(call.peer);
        if (observer != null) {
            for (String peer : connected) observer.messageArrived(peer);
            observer.connectionModeChanged();
        }
        scheduleDirect();
    }

    private ManualConnections manualConnections() throws IOException, GeneralSecurityException {
        if (manual == null) manual = new ManualConnections(state, createTransport(true));
        return manual;
    }

    static void inviteDirect(String name, java.util.function.Consumer<ManualConnections.Prepared> ready,
                             java.util.function.Consumer<String> error) {
        if (running == null) { error.accept("Bağlantı hazırlanıyor. Biraz sonra tekrar dene."); return; }
        try {
            MessageService service = running;
            service.manualConnections().createOffer(name, packet -> {
                service.manualStatus = "Davet hazır. Karşı telefondan gelen yanıtı aç.";
                ready.accept(packet);
            }, error);
        } catch (IOException failure) {
            error.accept(failure.getMessage());
        } catch (GeneralSecurityException | RuntimeException | LinkageError failure) {
            error.accept("P2P daveti başlatılamadı.");
        }
    }

    static void respondDirect(DirectInvite invite, String name, java.util.function.Consumer<ManualConnections.Prepared> ready,
                              java.util.function.Consumer<String> error) {
        if (running == null) { error.accept("Bağlantı hazırlanıyor. Dosyayı tekrar aç."); return; }
        try {
            MessageService service = running;
            service.manualConnections().respond(invite, name, packet -> {
                service.manualStatus = "Yanıt hazır. Gönderen telefon yanıtı açınca bağlantı kurulacak.";
                ready.accept(packet);
            }, error);
        } catch (IOException failure) {
            error.accept(failure.getMessage());
        } catch (GeneralSecurityException | RuntimeException | LinkageError failure) {
            error.accept("P2P yanıtı başlatılamadı.");
        }
    }

    static void applyDirectAnswer(DirectInvite answer) throws IOException {
        if (running == null || running.manual == null) throw new IOException("Açık davet bulunamadı. Yeni bir P2P daveti oluştur.");
        running.manual.applyAnswer(answer);
    }

    static ManualConnections.Prepared preparedDirect() {
        return running == null || running.manual == null ? null : running.manual.prepared();
    }

    static String directInvitationStatus() {
        return running == null ? "" : running.manualStatus;
    }

    static String directDiagnostic() {
        return running == null || running.manual == null ? "" : running.manual.transport.manualDiagnostic();
    }

    static boolean hybridConnected() {
        return running != null && running.relaySynchronized && InternetRelay.canSync(running.state);
    }

    static boolean manualConnected() {
        return running != null && running.manual != null && running.manual.transport.anyOpenChannel();
    }

    static void selectHybrid() {
        if (running != null && running.manual != null) running.manual.cancelPending();
    }

    static void forgetDirectPeer(String peer) {
        if (running != null && running.manual != null) running.manual.forget(peer);
    }

    private boolean hasManualChannel(String peer) {
        return manual != null && manual.transport.hasOpenChannel(peer);
    }

    private boolean sendDirect(String peer, String frame) {
        return (hasManualChannel(peer) && manual.transport.sendExisting(peer, frame))
                || (!InternetRelay.p2pOnly(state) && peers != null && peers.sendExisting(peer, frame));
    }

    private boolean queueSignal(String peer, List<String> parts, boolean direct) {
        String encoded = state.getString("encryption." + peer, "");
        boolean routeAvailable = direct ? hasManualChannel(peer)
                : InternetRelay.canSync(state) && signalQueue.size() + parts.size() <= 96;
        if (!routeAvailable || encoded.isEmpty() || !state.contains("contact." + peer)) return false;
        try {
            PublicKey encryption = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(encoded)));
            long now = System.currentTimeMillis();
            long expiry = SystemClock.elapsedRealtime() + PeerSignal.LIFETIME;
            Map<String, SignalFrame> frames = new LinkedHashMap<>();
            for (String part : parts) {
                String frame = MessageLink.createSignal(part, DeviceKeys.identity(), peer, encryption, now);
                frames.put(MessageLink.read(frame, now).id,
                        new SignalFrame(peer, frame, expiry, part.startsWith(CallSignal.PREFIX)));
            }
            if (direct) {
                for (SignalFrame frame : frames.values()) {
                    if (!manual.transport.sendExisting(peer, frame.frame)) return false;
                }
            } else {
                signalQueue.putAll(frames);
                requestRelay();
            }
            return true;
        } catch (IOException | GeneralSecurityException | IllegalArgumentException invalid) {
            return false;
        }
    }

    private void attemptDirect() {
        boolean relayEnabled = InternetRelay.canSync(state);
        if (usedRelay != relayEnabled) {
            usedRelay = relayEnabled;
            attempts.clear();
        }
        Map<String, ?> all = state.getAll();
        attempts.keySet().removeIf(id -> !all.containsKey(OUTBOX + id));
        long now = System.currentTimeMillis();
        long elapsed = SystemClock.elapsedRealtime();
        SharedPreferences.Editor expired = state.edit();
        boolean waiting = false;
        boolean fallback = false;
        for (Map.Entry<String, ?> item : all.entrySet()) {
            if (!item.getKey().startsWith(OUTBOX) || !(item.getValue() instanceof String)) continue;
            String frame = (String) item.getValue();
            try {
                MessageLink message = MessageLink.read(frame, now);
                if (message.signal || GameStore.outgoingChatExpired(state, message.id, now)
                        || !state.contains("contact." + message.recipient)) {
                    expired.remove(item.getKey()).remove(AttachmentTransfer.OUT + message.id);
                    GameStore.clearOutgoingChat(expired, message.id);
                    AttachmentFiles.file(this, message.id, ".sealed").delete();
                    attempts.remove(message.id);
                    continue;
                }
                boolean p2pOnly = InternetRelay.p2pOnly(state);
                if (message.p2pVideo && !p2pOnly) {
                    updatePeerStatus(message.recipient, "Video bekliyor · Sadece P2P bağlantısı gerekli");
                    continue;
                }
                PeerTransport direct;
                if (hasManualChannel(message.recipient)) direct = manual.transport;
                else if (p2pOnly) direct = null;
                else direct = relayEnabled ? transport() : peers;
                if (!relayEnabled && (direct == null || !direct.hasOpenChannel(message.recipient))) {
                    updatePeerStatus(message.recipient, p2pOnly ? "P2P davetiyle bağlantı bekleniyor"
                            : InternetRelay.enabled(state) ? "Yeni P2P bağlantısı için aile anahtarını kullan"
                            : "Yeni P2P bağlantısı için HTTPS aktarımını aç");
                    continue;
                }
                if (direct == null) {
                    updatePeerStatus(message.recipient, "P2P başlatılamadı · HTTPS devrede");
                    break;
                }
                DirectDelivery attempt = attempts.computeIfAbsent(message.id,
                        id -> state.contains(AttachmentTransfer.OUT + id)
                                ? new DirectDelivery(elapsed, 18_000) : new DirectDelivery(elapsed));
                if (!relayEnabled) {
                    if (attempt.retryDirect(elapsed, () -> direct.sendExisting(message.recipient, frame))) {
                        if (!message.p2pVideo) updatePeerStatus(message.recipient, "P2P bağlı");
                        else if (!directStatus(message.recipient).startsWith("Video")) {
                            updatePeerStatus(message.recipient, "Video · karşı telefon bekleniyor");
                        }
                    }
                    waiting = true;
                    continue;
                }
                if (attempt.usesRelay()) continue;
                if (attempt.update(elapsed, () -> direct.sendOrConnect(message.recipient, frame, true))) {
                    fallback = true;
                    if (attempt.sentDirectly()) {
                        updatePeerStatus(message.recipient, "P2P teslim onayı gelmedi · HTTPS devrede");
                    } else {
                        String status = peerStatus.getOrDefault(message.recipient, "");
                        if (status.equals("P2P karşı telefonun yanıtını bekliyor")) {
                            updatePeerStatus(message.recipient, "P2P karşı telefondan yanıt alamadı · HTTPS devrede");
                        } else if (status.equals("P2P için doğrudan ağ yolu bulunamadı")) {
                            updatePeerStatus(message.recipient, status + " · HTTPS devrede");
                        } else {
                            updatePeerStatus(message.recipient, "P2P kurulamadı · HTTPS devrede");
                        }
                    }
                } else {
                    waiting = true;
                }
            } catch (IOException | IllegalArgumentException invalid) {
                String id = item.getKey().substring(OUTBOX.length());
                expired.remove(item.getKey()).remove(AttachmentTransfer.OUT + id);
                if (ChatContent.uuid(id)) AttachmentFiles.file(this, id, ".sealed").delete();
                attempts.remove(id);
            }
        }
        expired.apply();
        if (fallback) requestRelay();
        if (waiting) main.postDelayed(directPoll, 600);
    }

    private static final class SignalFrame {
        final String to;
        final String frame;
        final long expires;

        final boolean call;

        SignalFrame(String to, String frame, long expires) {
            this(to, frame, expires, false);
        }

        SignalFrame(String to, String frame, long expires, boolean call) {
            this.to = to;
            this.frame = frame;
            this.expires = expires;
            this.call = call;
        }
    }

    private boolean receiveAck(String frame, String remoteSender, String remoteId, boolean direct)
            throws IOException, GeneralSecurityException, JSONException {
        String[] fields = frame.split(":", 3);
        if (fields.length != 3 || fields[1].length() != 36
                || (remoteId != null && !remoteId.equals(fields[1]))) return true;
        if (!direct && remoteSender != null) {
            String groupKey = GroupChat.packetKey(fields[1], remoteSender);
            String groupPacket = state.getString(groupKey, "");
            if (!groupPacket.isEmpty()) return receiveGroupAck(frame, remoteSender, groupKey, groupPacket);
        }
        String key = OUTBOX + fields[1];
        String packet = state.getString(key, "");
        if (packet.isEmpty()) return true;
        MessageLink link = MessageLink.read(packet, System.currentTimeMillis());
        if (link.p2pVideo && (!direct || !InternetRelay.p2pOnly(state))) return true;
        if (remoteSender != null && !remoteSender.equals(link.recipient)) return true;
        String signing = state.getString("signing." + link.recipient, "");
        if (signing.isEmpty()) return true;
        PublicKey recipient = signingKey(signing);
        if (!DeliveryReceipt.verifies(frame, link, recipient)) return true;
        SharedPreferences.Editor editor = state.edit().remove(key).remove(AttachmentTransfer.OUT + link.id);
        GameStore.clearOutgoingChat(editor, link.id);
        boolean profile = ProfileSync.markDelivered(state, editor, link);
        if (!profile) ChatHistory.markDelivered(state, editor, link.recipient, link.id, direct ? "P2P" : "HTTPS");
        if (!editor.commit()) return false;
        if (link.structured) AttachmentFiles.file(this, link.id, ".sealed").delete();
        attempts.remove(link.id);
        if (link.p2pVideo) updatePeerStatus(link.recipient, "Video teslim edildi · P2P");
        if (!profile && observer != null) observer.messageArrived(link.recipient);
        return true;
    }

    private static PublicKey signingKey(String encoded) throws GeneralSecurityException {
        byte[] key = Base64.getDecoder().decode(encoded);
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(key));
    }

    private boolean receiveGroupAck(String frame, String peer, String key, String packed)
            throws IOException, GeneralSecurityException, JSONException {
        String[] fields = packed.split("\n", 3);
        if (fields.length != 3) return true;
        GroupChat.Room room = GroupChat.get(state, fields[0]);
        if (room == null || !room.origin().equals(InternetRelay.origin(state))) return true;
        GroupChat.Member member = room.members().get(peer);
        MessageLink link = MessageLink.read(fields[2], System.currentTimeMillis());
        if (!link.group || !peer.equals(link.recipient) || member == null
                || !DeliveryReceipt.verifies(frame, link, member.signingKey())) return true;
        SharedPreferences.Editor editor = state.edit().remove(key);
        boolean delivered = "M".equals(fields[1]) && !GroupChat.hasPending(state, link.id, key);
        if (delivered) ChatHistory.markDelivered(state, editor, room.id(), link.id, "HTTPS");
        if (!editor.commit()) return false;
        if (delivered && observer != null) observer.messageArrived(room.id());
        return true;
    }

    private boolean consumeGroup(String frame, MessageLink link, String self, boolean waiting) {
        try {
            String seen = "seen.group." + link.sender + "." + link.id;
            SharedPreferences.Editor editor = state.edit();
            GroupChat.Incoming incoming = null;
            if (!state.contains(seen)) {
                String signing = state.getString("signing." + link.sender, "");
                GroupChat.Member member = signing.isEmpty() ? GroupChat.member(state, link.sender) : null;
                if (signing.isEmpty() && member == null) throw new GroupChat.AwaitingInvite();
                PublicKey key = member == null ? signingKey(signing) : member.signingKey();
                String text = link.open(key, DeviceKeys.messageKeys().getPrivate());
                incoming = GroupChat.receive(state, editor, link, text, self);
                editor.putLong(seen, link.createdAt);
            }
            String receipt = DeliveryReceipt.create(link, DeviceKeys.identity().getPrivate());
            editor.putString(InternetRelay.ACK_PREFIX + link.id, link.sender + "\n" + link.createdAt + "\n" + receipt);
            boolean unread = incoming != null && incoming.message()
                    && (observer == null || !observer.isChatVisible(incoming.roomId()));
            if (unread) editor.putInt(UNREAD + incoming.roomId(), unread(state, incoming.roomId()) + 1)
                    .putLong(LAST_UNREAD + incoming.roomId(), System.currentTimeMillis());
            if (!editor.commit()) return false;
            if (incoming != null && incoming.created()) checkWaitingGroups = true;
            if (observer != null && incoming != null && (incoming.created() || incoming.message())) {
                observer.messageArrived(incoming.roomId());
            }
            if (unread) refreshUnread(true);
            return true;
        } catch (GroupChat.AwaitingInvite pending) {
            return !waiting && GroupChat.defer(state, link, frame);
        } catch (IOException | GeneralSecurityException | JSONException | IllegalArgumentException invalid) {
            return true;
        }
    }

    private void retryWaitingGroups(String origin) {
        checkWaitingGroups = false;
        SharedPreferences.Editor finished = state.edit();
        try {
            String self = PairingLink.fingerprint(DeviceKeys.identity().getPublic());
            long now = System.currentTimeMillis();
            for (var entry : state.getAll().entrySet()) {
                if (!entry.getKey().startsWith(GroupChat.DEFERRED) || !(entry.getValue() instanceof String)) continue;
                String[] fields = ((String) entry.getValue()).split("\n", 2);
                try {
                    if (fields.length != 2) throw new IOException();
                    MessageLink link = MessageLink.read(fields[1], now);
                    if (!link.group || !self.equals(link.recipient)) throw new IOException();
                    if (!origin.equals(fields[0]) || !consumeGroup(fields[1], link, self, true)) continue;
                } catch (IOException | IllegalArgumentException invalid) { }
                finished.remove(entry.getKey()).remove(entry.getKey() + ".time");
            }
        } catch (GeneralSecurityException | IOException unavailable) {
            checkWaitingGroups = true;
        }
        finished.apply();
    }

    private boolean consume(String frame, String remoteSender, String remoteId, boolean direct) {
        return consume(frame, remoteSender, remoteId, direct, null);
    }

    private boolean consume(String frame, String remoteSender, String remoteId, boolean direct, JSONObject phoneContact) {
        try {
            if (frame.startsWith(DeliveryReceipt.PREFIX)) return receiveAck(frame, remoteSender, remoteId, direct);
            if (AttachmentWire.isFrame(frame)) {
                if (AttachmentWire.largeVideoFrame(frame)
                        && (!direct || !InternetRelay.p2pOnly(state) || !hasManualChannel(remoteSender))) return true;
                if (state.contains("contact." + remoteSender)) {
                    if (!direct) attachmentTraffic = SystemClock.elapsedRealtime() + 15_000;
                    attachments.receive(remoteSender, frame, direct);
                }
                return true;
            }
            if (!frame.startsWith(MessageLink.PREFIX)) return true;
            long now = System.currentTimeMillis();
            MessageLink link = MessageLink.read(frame, now);
            if (link.p2pVideo && (!direct || !InternetRelay.p2pOnly(state) || !hasManualChannel(remoteSender))) {
                // A completed download can be committed again when its P2P connection is restored.
                return !direct;
            }
            if (!remoteSender.equals(link.sender) || (remoteId != null && !link.id.equals(remoteId))) return true;
            String self = PairingLink.fingerprint(DeviceKeys.identity().getPublic());
            if (!link.recipient.equals(self)) return true;
            if (link.group) return direct || consumeGroup(frame, link, self, false);
            String person = state.getString("contact." + link.sender, "");
            String signing = state.getString("signing." + link.sender, "");
            PhoneDirectory.Contact discovered = null;
            PublicKey senderKey;
            if (person.isEmpty() || signing.isEmpty()) {
                if (direct || phoneContact == null) return true;
                discovered = PhoneDirectory.Contact.read(phoneContact);
                if (!discovered.id.equals(link.sender)) return true;
                senderKey = discovered.signing;
            } else {
                senderKey = signingKey(signing);
            }
            String text = link.open(senderKey, DeviceKeys.messageKeys().getPrivate());
            if (discovered != null) {
                SharedPreferences.Editor newContact = state.edit();
                discovered.save(state, newContact, person.isEmpty() ? discovered.name : person);
                if (!newContact.commit()) return false;
                if (observer != null) observer.messageArrived(link.sender);
            }
            if (link.signal) {
                if (ProfileSync.PROBE.equals(text) || ProfileSync.SUPPORTED.equals(text)) {
                    profiles.receiveSignal(link.sender, text);
                } else if (text.startsWith(CallSignal.PREFIX)) {
                    if (direct ? hasManualChannel(link.sender) : InternetRelay.enabled(state)) {
                        calls.receive(link.sender, text, link.createdAt, direct);
                    }
                } else if (!direct) {
                    PeerTransport peer = transport();
                    if (peer != null) peer.receiveSignal(link.sender, text);
                }
                return true;
            }
            ChatContent content = link.structured ? ChatContent.read(text) : null;
            if (content != null && content.largeVideo() != link.p2pVideo) return true;
            String seenKey = "seen." + (link.structured ? link.sender + "." : "") + link.id;
            boolean profile = content != null && content.profileRevision != 0;
            boolean latestProfile = profile && ProfileSync.isNew(state, link.sender, content);
            boolean fresh = !state.contains(seenKey);
            if (fresh && (!profile || latestProfile) && content != null && "F".equals(content.kind)
                    && !attachments.complete(link, frame)) {
                return attachments.offer(link, frame, content, direct);
            }
            String ack = DeliveryReceipt.create(link, DeviceKeys.identity().getPrivate());
            SharedPreferences.Editor editor = state.edit();
            if (!direct) editor.putString(InternetRelay.ACK_PREFIX + link.id,
                    link.sender + "\n" + link.createdAt + "\n" + ack);
            boolean visible = false;
            boolean newRow = fresh && !profile;
            String replacedProfileId = "";
            if (fresh && latestProfile) {
                replacedProfileId = ProfileSync.remoteId(state, link.sender, content.first);
                ProfileSync.receive(editor, link, content);
            }
            boolean replyQueued = false;
            boolean gameChat = false;
            if (fresh) {
                editor.putLong(seenKey, link.createdAt);
                state.getAll().forEach((name, value) -> {
                    if (name.startsWith("seen.") && value instanceof Long && (Long) value <= now - MessageLink.LIFETIME) {
                        editor.remove(name);
                    }
                });
                if (content != null && "G".equals(content.kind)) {
                    newRow = TicTacToe.apply(state, editor, link.sender, content, false);
                } else if (content != null && "B".equals(content.kind)) {
                    GameEvent game = GameEvent.read(content.wire);
                    newRow = GameStore.apply(state, editor, link.sender, game, false, link.createdAt, now);
                    replyQueued = game.action() == 'F';
                    gameChat = game.action() == 'T';
                }
                visible = observer != null && observer.isChatVisible(link.sender);
                if (newRow && !visible) editor.putInt(UNREAD + link.sender, unread(state, link.sender) + 1)
                        .putLong(LAST_UNREAD + link.sender, now);
                if (newRow) ChatHistory.append(state, editor, link.sender,
                        content == null ? text : content.label(), false, link, content == null ? null :
                                "F".equals(content.kind) ? "F" : content.wire);
            }
            if (!editor.commit()) return false;
            if (!replacedProfileId.isEmpty()) AttachmentFiles.clean(this, replacedProfileId);
            if (profile && !latestProfile && "F".equals(content.kind) && fresh) {
                AttachmentFiles.clean(this, AttachmentFiles.incomingId(link.sender, link.id));
            }
            if (direct && !sendDirect(link.sender, ack) && !InternetRelay.p2pOnly(state)) {
                state.edit().putString(InternetRelay.ACK_PREFIX + link.id,
                        link.sender + "\n" + link.createdAt + "\n" + ack).apply();
                requestRelay();
            }
            if (replyQueued) sendQueued();
            if (gameChat) purgeGameChat();
            if (fresh && observer != null) {
                if (!profile) observer.messageArrived(link.sender);
                else if (latestProfile) observer.profileChanged(link.sender);
            }
            if (newRow && !visible) refreshUnread(true);
            return true;
        } catch (GameStore.AwaitingPrevious pending) {
            return false;
        } catch (IOException | GeneralSecurityException | IllegalArgumentException invalid) {
            return true;
        } catch (JSONException storage) {
            return false;
        }
    }

    private Notification serviceNotification() {
        PendingIntent stop = PendingIntent.getService(this, 0, new Intent(this, MessageService.class)
                .setAction(STOP), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent battery = PendingIntent.getActivity(this, 2, new Intent(
                android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, SERVICE_CHANNEL)
                .setSmallIcon(R.drawable.ic_message_notification)
                .setContentTitle("CloseCells bağlı")
                .setContentText("Mesajları dinliyor.")
                .setContentIntent(openChat(null)).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Pil ayarları", battery).build())
                .addAction(new Notification.Action.Builder(null, "Durdur", stop).build())
                .build();
    }

    private PendingIntent openChat(String person) {
        Intent intent = new Intent(this, MainActivity.class)
                .setAction(OPEN_CHAT)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (person != null) intent.putExtra(PERSON, person);
        return PendingIntent.getActivity(this, person == null ? 1 : person.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static int unread(SharedPreferences state, String person) {
        return state.getInt(UNREAD + person, 0);
    }

    static void markRead(SharedPreferences state, String person) {
        if (unread(state, person) == 0) return;
        state.edit().remove(UNREAD + person).remove(LAST_UNREAD + person).apply();
        if (running != null) running.refreshUnread(false);
    }

    static void refreshBadge() {
        if (running != null) running.refreshUnread(false);
    }

    private void refreshUnread(boolean newArrival) {
        int total = 0;
        String latest = null;
        long latestTime = -1;
        for (java.util.Map.Entry<String, ?> item : state.getAll().entrySet()) {
            if (!item.getKey().startsWith(UNREAD) || !(item.getValue() instanceof Integer)) continue;
            String person = item.getKey().substring(UNREAD.length());
            int count = (Integer) item.getValue();
            if (count <= 0 || (!state.contains("contact." + person) && !GroupChat.exists(state, person))) continue;
            total += count;
            long received = state.getLong(LAST_UNREAD + person, 0);
            if (received > latestTime) {
                latestTime = received;
                latest = person;
            }
        }
        if (total == 0) {
            notifications.cancel(UNREAD_ID);
            return;
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) return;
        String summary = total + " okunmamış mesaj";
        Notification publicVersion = new Notification.Builder(this, MESSAGE_CHANNEL)
                .setSmallIcon(R.drawable.ic_message_notification)
                .setContentTitle("CloseCells").setContentText(summary).build();
        Notification notification = new Notification.Builder(this, MESSAGE_CHANNEL)
                .setSmallIcon(R.drawable.ic_message_notification)
                .setContentTitle("CloseCells").setContentText(summary).setNumber(total)
                .setBadgeIconType(Notification.BADGE_ICON_SMALL)
                .setOnlyAlertOnce(!newArrival)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(publicVersion)
                .setContentIntent(openChat(latest)).setAutoCancel(false).build();
        notifications.notify(UNREAD_ID, notification);
    }

    @Override
    public void onDestroy() {
        callReturnShortcut.hide();
        running = null;
        if (observer != null) observer.connectionModeChanged();
        if (connectivity != null && networkCallback != null) {
            try { connectivity.unregisterNetworkCallback(networkCallback); }
            catch (RuntimeException ignored) { }
            networkCallback = null;
        }
        calls.close();
        attachments.close();
        profiles.close();
        main.removeCallbacksAndMessages(null);
        relayWorker.shutdownNow();
        if (peers != null) peers.close();
        if (manual != null) manual.transport.close();
        if (wake != null && wake.isHeld()) wake.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
