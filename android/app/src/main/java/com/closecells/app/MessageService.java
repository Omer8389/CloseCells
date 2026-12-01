package com.closecells.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import org.json.JSONException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;

public final class MessageService extends Service {
    private static final String STOP = "com.closecells.app.STOP_LOCAL_SERVICE";
    static final String OPEN_CHAT = "com.closecells.app.OPEN_CHAT";
    static final String PERSON = "person";
    private static final String SERVICE_CHANNEL = "closecells-local-service";
    private static final String MESSAGE_CHANNEL = "closecells-new-messages";
    private static final int SERVICE_ID = 180;
    private static final int UNREAD_ID = 181;
    private static final String UNREAD = "unread.";
    private static final String LAST_UNREAD = "unread-time.";
    static final String OUTBOX = "outbox.";
    static final String PEER = "peer.";
    private static final String BATTERY = "com.closecells.app.BATTERY";
    private static LocalTransport network;
    private static MessageService running;
    private final Runnable retry = this::retryOutbox;
    private final java.util.concurrent.ExecutorService outgoing =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private static Observer observer;

    interface Observer {
        void ready();
        void control(String frame, InetSocketAddress source);
        void messageArrived(String person);
        boolean isChatVisible(String person);
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private WifiManager.MulticastLock multicast;
    private WifiManager.WifiLock wifi;
    private PowerManager.WakeLock wake;
    private SharedPreferences state;
    private NotificationManager notifications;

    static void attach(Observer next) {
        observer = next;
        if (network != null) next.ready();
    }

    static void detach(Observer previous) {
        if (observer == previous) observer = null;
    }

    static LocalTransport transport() {
        return network;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        running = this;
        state = getSharedPreferences("closecells", MODE_PRIVATE);
        notifications = getSystemService(NotificationManager.class);
        NotificationChannel connection = new NotificationChannel(
                SERVICE_CHANNEL, "Yerel bağlantı", NotificationManager.IMPORTANCE_LOW);
        connection.setShowBadge(false);
        notifications.createNotificationChannel(connection);
        NotificationChannel messages = new NotificationChannel(
                MESSAGE_CHANNEL, "Yeni mesajlar", NotificationManager.IMPORTANCE_DEFAULT);
        messages.setLockscreenVisibility(Notification.VISIBILITY_PRIVATE);
        messages.setShowBadge(true);
        notifications.createNotificationChannel(messages);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(SERVICE_ID, serviceNotification());
        refreshUnread(false);
        if (network == null) {
            try {
                network = new LocalTransport((frame, source) -> main.post(() -> receive(frame, source)));
                acquireLocks();
                if (observer != null) observer.ready();
                sendQueued();
            } catch (SocketException error) {
                stopSelf();
                return START_NOT_STICKY;
            }
        }
        return START_STICKY;
    }

    private void acquireLocks() {
        WifiManager manager = getApplicationContext().getSystemService(WifiManager.class);
        if (manager != null) {
            multicast = manager.createMulticastLock("CloseCells:local");
            multicast.setReferenceCounted(false);
            multicast.acquire();
            wifi = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "CloseCells:local");
            wifi.setReferenceCounted(false);
            wifi.acquire();
        }
        PowerManager power = getSystemService(PowerManager.class);
        wake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "CloseCells:local");
        wake.setReferenceCounted(false);
        wake.acquire();
    }

    static void sendQueued() {
        if (running == null) return;
        running.main.removeCallbacks(running.retry);
        running.main.post(running.retry);
    }

    static void rememberPeer(SharedPreferences state, String person, InetSocketAddress address) {
        if (address.getAddress() == null) return;
        String ip = address.getAddress().getHostAddress();
        if (!ip.equals(state.getString(PEER + person, ""))) state.edit().putString(PEER + person, ip).apply();
    }

    private void retryOutbox() {
        LocalTransport transport = network;
        if (transport == null) return;
        java.util.ArrayList<String[]> pending = new java.util.ArrayList<>();
        long now = System.currentTimeMillis();
        SharedPreferences.Editor expired = state.edit();
        state.getAll().forEach((key, value) -> {
            if (!key.startsWith(OUTBOX) || !(value instanceof String)) return;
            try {
                String packet = (String) value;
                MessageLink link = MessageLink.read(packet, now);
                if (!state.contains("contact." + link.recipient)) {
                    expired.remove(key);
                    return;
                }
                pending.add(new String[]{packet, state.getString(PEER + link.recipient, "")});
            } catch (IOException | IllegalArgumentException error) {
                expired.remove(key);
            }
        });
        expired.apply();
        if (pending.isEmpty()) return;
        outgoing.execute(() -> {
            for (String[] item : pending) {
                if (!item[1].isEmpty()) {
                    try { transport.sendToPeer(item[0], item[1]); }
                    catch (IOException ignored) { /* Broadcast can rediscover the contact. */ }
                }
                try { transport.broadcast(item[0]); }
                catch (IOException ignored) { /* Next retry can reconnect. */ }
            }
        });
        main.postDelayed(retry, 7500);
    }

    private void receiveAck(String frame, InetSocketAddress source)
            throws IOException, GeneralSecurityException, JSONException {
        String[] fields = frame.split(":", 3);
        if (fields.length != 3 || fields[1].length() != 36) return;
        String key = OUTBOX + fields[1];
        String packet = state.getString(key, "");
        if (packet.isEmpty()) return;
        MessageLink link = MessageLink.read(packet, System.currentTimeMillis());
        String signing = state.getString("signing." + link.recipient, "");
        if (signing.isEmpty()) return;
        PublicKey recipient = signingKey(signing);
        if (!DeliveryReceipt.verifies(frame, link, recipient)) return;
        if (ChatHistory.markDelivered(state, state.edit().remove(key), link.recipient, link.id).commit()) {
            rememberPeer(state, link.recipient, source);
            if (observer != null) observer.messageArrived(link.recipient);
        }
    }

    private static PublicKey signingKey(String encoded) throws GeneralSecurityException {
        byte[] key = Base64.getDecoder().decode(encoded);
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(key));
    }

    private void receive(String frame, InetSocketAddress source) {
        LocalTransport transport = network;
        if (transport == null) return;
        if (frame.startsWith(DeliveryReceipt.PREFIX)) {
            try { receiveAck(frame, source); }
            catch (IOException | GeneralSecurityException | JSONException | IllegalArgumentException ignored) { }
            return;
        }
        if (!frame.startsWith(MessageLink.PREFIX)) {
            if (observer != null) observer.control(frame, source);
            return;
        }
        try {
            long now = System.currentTimeMillis();
            MessageLink link = MessageLink.read(frame, now);
            if (!link.recipient.equals(PairingLink.fingerprint(DeviceKeys.identity().getPublic()))) return;
            String person = state.getString("contact." + link.sender, "");
            String signing = state.getString("signing." + link.sender, "");
            if (person.isEmpty() || signing.isEmpty()) return;
            String text = link.open(signingKey(signing), DeviceKeys.messageKeys().getPrivate());
            rememberPeer(state, link.sender, source);
            String seenKey = "seen." + link.id;
            if (!state.contains(seenKey)) {
                SharedPreferences.Editor editor = state.edit().putLong(seenKey, link.createdAt);
                state.getAll().forEach((name, value) -> {
                    if (name.startsWith("seen.") && value instanceof Long && (Long) value <= now - MessageLink.LIFETIME) {
                        editor.remove(name);
                    }
                });
                boolean visible = observer != null && observer.isChatVisible(link.sender);
                if (!visible) editor.putInt(UNREAD + link.sender, unread(state, link.sender) + 1)
                        .putLong(LAST_UNREAD + link.sender, now);
                if (!ChatHistory.append(state, editor, link.sender, text, false, link).commit()) return;
                if (observer != null) observer.messageArrived(link.sender);
                if (!visible) refreshUnread(true);
            }
            String ack = DeliveryReceipt.create(link, DeviceKeys.identity().getPrivate());
            new Thread(() -> {
                try { transport.send(ack, source); }
                catch (IOException ignored) { /* Retry uses the same message ID. */ }
            }, "CloseCells teslim onayı").start();
        } catch (IOException | GeneralSecurityException | JSONException | IllegalArgumentException ignored) {
            // Only validated and saved messages receive a delivery receipt.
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
                .setContentText("Yerel ağ mesajlarını dinliyor.")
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
            if (count <= 0 || !state.contains("contact." + person)) continue;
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
        main.removeCallbacksAndMessages(null);
        running = null;
        outgoing.shutdownNow();
        if (network != null) network.close();
        network = null;
        if (multicast != null && multicast.isHeld()) multicast.release();
        if (wifi != null && wifi.isHeld()) wifi.release();
        if (wake != null && wake.isHeld()) wake.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
