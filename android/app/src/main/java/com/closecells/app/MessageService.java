package com.closecells.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;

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
    private final Runnable relayPoll = this::pollRelay;
    private final java.util.concurrent.ExecutorService relayWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.LinkedHashMap<String, JSONObject> relayReceived = new java.util.LinkedHashMap<>();
    private boolean relayBusy;
    private boolean relayRefreshRequested;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private int relayOffset;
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
        watchDefaultNetwork();
    }

    private void watchDefaultNetwork() {
        connectivity = getSystemService(ConnectivityManager.class);
        if (connectivity == null) return;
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
            ensureLocalTransport();
            sendQueued();
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(SERVICE_ID, serviceNotification());
        refreshUnread(false);
        acquireWakeLock();
        ensureLocalTransport();
        sendQueued();
        return START_STICKY;
    }

    private void ensureLocalTransport() {
        if (network != null && !network.isClosed()) return;
        if (network != null) network.close();
        network = null;
        try {
            network = new LocalTransport((frame, source) -> main.post(() -> receive(frame, source)));
        } catch (SocketException | SecurityException unavailable) {
            // LAN failure must never prevent HTTPS relay polling.
            return;
        }
        acquireWifiLocks();
        if (observer != null) observer.ready();
    }

    private void acquireWifiLocks() {
        WifiManager manager = getApplicationContext().getSystemService(WifiManager.class);
        if (manager == null) return;
        try {
            if (multicast == null) {
                multicast = manager.createMulticastLock("CloseCells:local");
                multicast.setReferenceCounted(false);
            }
            if (!multicast.isHeld()) multicast.acquire();
        } catch (RuntimeException unavailable) {
            // Optional LAN optimization.
        }
        try {
            if (wifi == null) {
                wifi = manager.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "CloseCells:local");
                wifi.setReferenceCounted(false);
            }
            if (!wifi.isHeld()) wifi.acquire();
        } catch (RuntimeException unavailable) {
            // Optional LAN optimization.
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

    static void sendQueued() {
        if (running == null) return;
        running.main.removeCallbacks(running.retry);
        running.main.post(running.retry);
        requestRelay();
    }

    static void requestRelay() {
        if (running == null) return;
        running.main.removeCallbacks(running.relayPoll);
        running.main.post(running.relayPoll);
    }

    private JSONObject relayPacket(String to, String id, String frame) throws JSONException {
        return new JSONObject().put("to", to).put("id", id).put("frame", frame);
    }

    private void pollRelay() {
        String origin = state.getString(InternetRelay.URL_KEY, "");
        String access = state.getString(InternetRelay.ACCESS_KEY, "");
        if (origin.isEmpty() || access.isEmpty()) return;
        if (relayBusy) {
            relayRefreshRequested = true;
            return;
        }
        relayRefreshRequested = false;
        try {
            long now = System.currentTimeMillis();
            JSONArray outgoing = new JSONArray();
            JSONArray received = new JSONArray();
            java.util.ArrayList<String> sentReceivedKeys = new java.util.ArrayList<>();
            java.util.HashMap<String, String> sentAcks = new java.util.HashMap<>();
            java.util.ArrayList<String> messages = new java.util.ArrayList<>();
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
                    if (createdAt <= now - MessageLink.LIFETIME || !state.contains("contact." + to)) {
                        expired.remove(key);
                        continue;
                    }
                    outgoing.put(relayPacket(to, id, packed.substring(endTime + 1)));
                    sentAcks.put(to + ":" + id, packed);
                } else if (key.startsWith(OUTBOX)) {
                    messages.add(packed);
                }
            }
            java.util.Collections.sort(messages);
            int checked = 0;
            while (checked < messages.size() && outgoing.length() < 20) {
                String frame = messages.get(Math.floorMod(relayOffset, messages.size()));
                relayOffset++;
                checked++;
                try {
                    MessageLink link = MessageLink.read(frame, now);
                    if (state.contains("contact." + link.recipient)) {
                        outgoing.put(relayPacket(link.recipient, link.id, frame));
                    }
                } catch (IOException | IllegalArgumentException ignored) { }
            }
            expired.apply();
            for (java.util.Map.Entry<String, JSONObject> entry : relayReceived.entrySet()) {
                if (received.length() == 20) break;
                received.put(entry.getValue());
                sentReceivedKeys.add(entry.getKey());
            }
            JSONObject payload = new JSONObject().put("time", now).put("nonce", java.util.UUID.randomUUID().toString())
                    .put("outgoing", outgoing).put("received", received);
            relayBusy = true;
            relayWorker.execute(() -> {
                JSONObject reply = null;
                String failure = "";
                try { reply = InternetRelay.exchange(connectivity, origin, access, payload); }
                catch (IOException | GeneralSecurityException | JSONException | SecurityException error) {
                    failure = InternetRelay.explain(error);
                }
                JSONObject result = reply;
                String status = failure;
                main.post(() -> finishRelay(origin, access, result, status, sentReceivedKeys, sentAcks));
            });
        } catch (JSONException failure) {
            main.postDelayed(relayPoll, 10_000);
        }
    }

    private void finishRelay(String origin, String access, JSONObject result, String failure,
            java.util.ArrayList<String> sentReceived, java.util.HashMap<String, String> sentAcks) {
        if (running != this) return;
        relayBusy = false;
        if (!origin.equals(state.getString(InternetRelay.URL_KEY, ""))
                || !access.equals(state.getString(InternetRelay.ACCESS_KEY, ""))) {
            relayReceived.clear();
            requestRelay();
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
                String saved = sentAcks.get(item.optString("to") + ":" + id);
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
                if (consume(frame, null, from, id)) {
                    try {
                        relayReceived.put(from + ":" + id, new JSONObject().put("from", from).put("id", id));
                    } catch (JSONException ignored) { }
                }
            }
        }
        main.removeCallbacks(relayPoll);
        if (relayRefreshRequested) main.post(relayPoll);
        else main.postDelayed(relayPoll, result == null ? 12_000 : 6_000);
    }

    static void rememberPeer(SharedPreferences state, String person, InetSocketAddress address) {
        if (address == null || address.getAddress() == null) return;
        String ip = address.getAddress().getHostAddress();
        if (!ip.equals(state.getString(PEER + person, ""))) state.edit().putString(PEER + person, ip).apply();
    }

    private void retryOutbox() {
        ensureLocalTransport();
        LocalTransport transport = network;
        if (transport == null) {
            main.postDelayed(retry, 7500);
            return;
        }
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

    private boolean receiveAck(String frame, InetSocketAddress source, String remoteSender, String remoteId)
            throws IOException, GeneralSecurityException, JSONException {
        String[] fields = frame.split(":", 3);
        if (fields.length != 3 || fields[1].length() != 36
                || (remoteId != null && !remoteId.equals(fields[1]))) return true;
        String key = OUTBOX + fields[1];
        String packet = state.getString(key, "");
        if (packet.isEmpty()) return true;
        MessageLink link = MessageLink.read(packet, System.currentTimeMillis());
        if (remoteSender != null && !remoteSender.equals(link.recipient)) return true;
        String signing = state.getString("signing." + link.recipient, "");
        if (signing.isEmpty()) return true;
        PublicKey recipient = signingKey(signing);
        if (!DeliveryReceipt.verifies(frame, link, recipient)) return true;
        if (!ChatHistory.markDelivered(state, state.edit().remove(key), link.recipient, link.id).commit()) return false;
        rememberPeer(state, link.recipient, source);
        if (observer != null) observer.messageArrived(link.recipient);
        return true;
    }

    private static PublicKey signingKey(String encoded) throws GeneralSecurityException {
        byte[] key = Base64.getDecoder().decode(encoded);
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(key));
    }

    private void receive(String frame, InetSocketAddress source) {
        consume(frame, source, null, null);
    }

    private boolean consume(String frame, InetSocketAddress source, String remoteSender, String remoteId) {
        try {
            if (frame.startsWith(DeliveryReceipt.PREFIX)) return receiveAck(frame, source, remoteSender, remoteId);
            if (!frame.startsWith(MessageLink.PREFIX)) {
                if (source != null && observer != null) observer.control(frame, source);
                return true;
            }
            long now = System.currentTimeMillis();
            MessageLink link = MessageLink.read(frame, now);
            if (remoteSender != null && (!remoteSender.equals(link.sender) || !link.id.equals(remoteId))) return true;
            if (!link.recipient.equals(PairingLink.fingerprint(DeviceKeys.identity().getPublic()))) return true;
            String person = state.getString("contact." + link.sender, "");
            String signing = state.getString("signing." + link.sender, "");
            if (person.isEmpty() || signing.isEmpty()) return true;
            String text = link.open(signingKey(signing), DeviceKeys.messageKeys().getPrivate());
            rememberPeer(state, link.sender, source);
            String ack = DeliveryReceipt.create(link, DeviceKeys.identity().getPrivate());
            SharedPreferences.Editor editor = state.edit();
            if (source == null) editor.putString(InternetRelay.ACK_PREFIX + link.id,
                    link.sender + "\n" + link.createdAt + "\n" + ack);
            String seenKey = "seen." + link.id;
            boolean fresh = !state.contains(seenKey);
            boolean visible = false;
            if (fresh) {
                editor.putLong(seenKey, link.createdAt);
                state.getAll().forEach((name, value) -> {
                    if (name.startsWith("seen.") && value instanceof Long && (Long) value <= now - MessageLink.LIFETIME) {
                        editor.remove(name);
                    }
                });
                visible = observer != null && observer.isChatVisible(link.sender);
                if (!visible) editor.putInt(UNREAD + link.sender, unread(state, link.sender) + 1)
                        .putLong(LAST_UNREAD + link.sender, now);
                ChatHistory.append(state, editor, link.sender, text, false, link);
            }
            if (!editor.commit()) return false;
            if (fresh && observer != null) observer.messageArrived(link.sender);
            if (fresh && !visible) refreshUnread(true);
            LocalTransport transport = network;
            if (source != null && transport != null) {
                outgoing.execute(() -> {
                    try { transport.send(ack, source); }
                    catch (IOException ignored) { /* Retry uses the same message ID. */ }
                });
            }
            return true;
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
        running = null;
        if (connectivity != null && networkCallback != null) {
            try { connectivity.unregisterNetworkCallback(networkCallback); }
            catch (RuntimeException ignored) { }
            networkCallback = null;
        }
        main.removeCallbacksAndMessages(null);
        outgoing.shutdownNow();
        relayWorker.shutdownNow();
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
