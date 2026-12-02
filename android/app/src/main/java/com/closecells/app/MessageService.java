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
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;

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
    private static final String STOP = "com.closecells.app.STOP_INTERNET_SERVICE";
    static final String OPEN_CHAT = "com.closecells.app.OPEN_CHAT";
    static final String PERSON = "person";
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
    private AttachmentTransfer attachments;
    private final Map<String, SignalFrame> attachmentQueue = new LinkedHashMap<>();
    private long attachmentTraffic;
    private Network defaultNetwork;
    private boolean directUnavailable;
    private boolean usedRelay;
    private final Runnable relayPoll = this::pollRelay;
    private final java.util.concurrent.ExecutorService relayWorker =
            java.util.concurrent.Executors.newSingleThreadExecutor();
    private final java.util.LinkedHashMap<String, JSONObject> relayReceived = new java.util.LinkedHashMap<>();
    private boolean relayBusy;
    private boolean relayRefreshRequested;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private int relayOffset;
    private static Observer observer;

    interface Observer {
        void messageArrived(String person);
        void routeChanged(String person);
        boolean isChatVisible(String person);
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
        attachments = new AttachmentTransfer(this, state, main, new AttachmentTransfer.Route() {
            @Override public boolean direct(String person, String frame) {
                return peers != null && peers.sendExisting(person, frame);
            }

            @Override public void relay(String person, String frame) {
                if (!InternetRelay.canSync(state) || attachmentQueue.size() >= 96) return;
                String key = java.util.UUID.randomUUID().toString();
                attachmentQueue.put(key, new SignalFrame(person, frame, SystemClock.elapsedRealtime() + 30_000));
                requestRelay();
            }

            @Override public void directProgress(String id) {
                DirectDelivery attempt = attempts.get(id);
                if (attempt != null) attempt.progress(SystemClock.elapsedRealtime());
            }

            @Override public boolean finish(String frame, String person, String id, boolean direct) {
                return consume(frame, person, id, direct);
            }
        });
        notifications = getSystemService(NotificationManager.class);
        NotificationChannel connection = new NotificationChannel(
                SERVICE_CHANNEL, "İnternet bağlantısı", NotificationManager.IMPORTANCE_LOW);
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
            Network active = connectivity.getActiveNetwork();
            if (!java.util.Objects.equals(defaultNetwork, active)) {
                defaultNetwork = active;
                signalQueue.clear();
                if (peers != null) peers.reset();
            }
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
        sendQueued();
        return START_STICKY;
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

    private void pollRelay() {
        String origin = InternetRelay.origin(state);
        String access = state.getString(InternetRelay.ACCESS_KEY, "");
        if (!InternetRelay.enabled(state)) {
            signalQueue.clear();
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
            while (checked < messages.size() && outgoing.length() < messageSlots) {
                String frame = messages.get(Math.floorMod(relayOffset, messages.size()));
                relayOffset++;
                checked++;
                try {
                    MessageLink link = MessageLink.read(frame, now);
                    DirectDelivery attempt = attempts.get(link.id);
                    if (state.contains("contact." + link.recipient)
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
                try { reply = InternetRelay.exchange(connectivity, origin, access, payload); }
                catch (IOException | GeneralSecurityException | JSONException | SecurityException error) {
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
            try { InternetRelay.checkConnection(connectivity, origin); }
            catch (IOException | JSONException | SecurityException error) { failure = InternetRelay.explain(error); }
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
        }
        main.removeCallbacks(relayPoll);
        if (relayRefreshRequested) main.post(relayPoll);
        else if (result == null) main.postDelayed(relayPoll, 12_000);
        else {
            boolean negotiating = (peers != null && peers.isNegotiating())
                    || attempts.values().stream().anyMatch(attempt -> !attempt.usesRelay());
            boolean transferring = !attachmentQueue.isEmpty() || attachments.active()
                    || SystemClock.elapsedRealtime() < attachmentTraffic;
            main.postDelayed(relayPoll, negotiating || transferring || !signalQueue.isEmpty() ? 1200 : 6_000);
        }
    }

    private PeerTransport transport() {
        if (peers == null && !directUnavailable) {
            try {
                String self = PairingLink.fingerprint(DeviceKeys.identity().getPublic());
                peers = new PeerTransport(this, main, self, new PeerTransport.Listener() {
                    @Override public boolean signal(String peer, List<String> parts) {
                        return queueSignal(peer, parts);
                    }
                    @Override public void received(String peer, String frame) {
                        consume(frame, peer, null, true);
                    }
                    @Override public void status(String peer, String status) {
                        updatePeerStatus(peer, status);
                    }
                    @Override public void changed() {
                        if (running == MessageService.this) scheduleDirect();
                    }
                });
            } catch (IOException | GeneralSecurityException | RuntimeException | LinkageError unavailable) {
                directUnavailable = true;
                requestRelay();
            }
        }
        return peers;
    }

    private boolean queueSignal(String peer, List<String> parts) {
        String encoded = state.getString("encryption." + peer, "");
        if (!InternetRelay.canSync(state) || encoded.isEmpty() || !state.contains("contact." + peer)
                || signalQueue.size() + parts.size() > 96) {
            return false;
        }
        try {
            PublicKey encryption = KeyFactory.getInstance("RSA")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(encoded)));
            long now = System.currentTimeMillis();
            long expiry = SystemClock.elapsedRealtime() + PeerSignal.LIFETIME;
            Map<String, SignalFrame> frames = new LinkedHashMap<>();
            for (String part : parts) {
                String frame = MessageLink.createSignal(part, DeviceKeys.identity(), peer, encryption, now);
                frames.put(MessageLink.read(frame, now).id, new SignalFrame(peer, frame, expiry));
            }
            signalQueue.putAll(frames);
            requestRelay();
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
                if (message.signal || !state.contains("contact." + message.recipient)) {
                    expired.remove(item.getKey()).remove(AttachmentTransfer.OUT + message.id);
                    AttachmentFiles.file(this, message.id, ".sealed").delete();
                    attempts.remove(message.id);
                    continue;
                }
                PeerTransport direct = relayEnabled ? transport() : peers;
                if (!relayEnabled && (direct == null || !direct.hasOpenChannel(message.recipient))) {
                    updatePeerStatus(message.recipient, InternetRelay.enabled(state)
                            ? "Yeni P2P bağlantısı için numaranı kaydet"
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
                        updatePeerStatus(message.recipient, "P2P bağlı");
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

        SignalFrame(String to, String frame, long expires) {
            this.to = to;
            this.frame = frame;
            this.expires = expires;
        }
    }

    private boolean receiveAck(String frame, String remoteSender, String remoteId, boolean direct)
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
        SharedPreferences.Editor editor = state.edit().remove(key).remove(AttachmentTransfer.OUT + link.id);
        if (!ChatHistory.markDelivered(state, editor, link.recipient, link.id,
                direct ? "P2P" : "HTTPS").commit()) return false;
        if (link.structured) AttachmentFiles.file(this, link.id, ".sealed").delete();
        attempts.remove(link.id);
        if (observer != null) observer.messageArrived(link.recipient);
        return true;
    }

    private static PublicKey signingKey(String encoded) throws GeneralSecurityException {
        byte[] key = Base64.getDecoder().decode(encoded);
        return KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(key));
    }

    private boolean consume(String frame, String remoteSender, String remoteId, boolean direct) {
        return consume(frame, remoteSender, remoteId, direct, null);
    }

    private boolean consume(String frame, String remoteSender, String remoteId, boolean direct, JSONObject phoneContact) {
        try {
            if (frame.startsWith(DeliveryReceipt.PREFIX)) return receiveAck(frame, remoteSender, remoteId, direct);
            if (frame.startsWith(AttachmentWire.PREFIX)) {
                if (state.contains("contact." + remoteSender)) {
                    if (!direct) attachmentTraffic = SystemClock.elapsedRealtime() + 15_000;
                    attachments.receive(remoteSender, frame, direct);
                }
                return true;
            }
            if (!frame.startsWith(MessageLink.PREFIX)) return true;
            long now = System.currentTimeMillis();
            MessageLink link = MessageLink.read(frame, now);
            if (!remoteSender.equals(link.sender) || (remoteId != null && !link.id.equals(remoteId))) return true;
            if (!link.recipient.equals(PairingLink.fingerprint(DeviceKeys.identity().getPublic()))) return true;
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
                if (!direct) {
                    PeerTransport peer = transport();
                    if (peer != null) peer.receiveSignal(link.sender, text);
                }
                return true;
            }
            ChatContent content = link.structured ? ChatContent.read(text) : null;
            String seenKey = "seen." + (link.structured ? link.sender + "." : "") + link.id;
            boolean fresh = !state.contains(seenKey);
            if (fresh && content != null && "F".equals(content.kind)
                    && !attachments.complete(link, frame)) {
                return attachments.offer(link, frame, content, direct);
            }
            String ack = DeliveryReceipt.create(link, DeviceKeys.identity().getPrivate());
            SharedPreferences.Editor editor = state.edit();
            if (!direct) editor.putString(InternetRelay.ACK_PREFIX + link.id,
                    link.sender + "\n" + link.createdAt + "\n" + ack);
            boolean visible = false;
            boolean newRow = fresh;
            if (fresh) {
                editor.putLong(seenKey, link.createdAt);
                state.getAll().forEach((name, value) -> {
                    if (name.startsWith("seen.") && value instanceof Long && (Long) value <= now - MessageLink.LIFETIME) {
                        editor.remove(name);
                    }
                });
                if (content != null && "G".equals(content.kind)) {
                    newRow = TicTacToe.apply(state, editor, link.sender, content, false);
                }
                visible = observer != null && observer.isChatVisible(link.sender);
                if (newRow && !visible) editor.putInt(UNREAD + link.sender, unread(state, link.sender) + 1)
                        .putLong(LAST_UNREAD + link.sender, now);
                if (newRow) ChatHistory.append(state, editor, link.sender,
                        content == null ? text : content.label(), false, link, content == null ? null :
                                "F".equals(content.kind) ? "F" : content.wire);
            }
            if (!editor.commit()) return false;
            if (direct && (peers == null || !peers.sendExisting(link.sender, ack))) {
                state.edit().putString(InternetRelay.ACK_PREFIX + link.id,
                        link.sender + "\n" + link.createdAt + "\n" + ack).apply();
                requestRelay();
            }
            if (fresh && observer != null) observer.messageArrived(link.sender);
            if (newRow && !visible) refreshUnread(true);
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
        attachments.close();
        main.removeCallbacksAndMessages(null);
        relayWorker.shutdownNow();
        if (peers != null) peers.close();
        if (wake != null && wake.isHeld()) wake.release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
