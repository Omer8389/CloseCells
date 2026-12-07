package com.closecells.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class ProfileSync {
    static final String PROBE = "PROFILE|?";
    static final String SUPPORTED = "PROFILE|1";
    private static final String LOCAL = "profile.local.";
    private static final String REMOTE = "profile.remote.";
    private static final String OUT = "profile.sent.";
    private static final String SUPPORT = "profile.support.";
    private static final String[] SLOTS = {"i", "v"};

    interface Route {
        boolean signal(String peer, String value);
        boolean available(String peer);
        boolean largeVideoAvailable(String peer);
    }

    private final Context context;
    private final SharedPreferences state;
    private final Handler main;
    private final Route route;
    private final Map<String, Long> probes = new HashMap<>();
    private final Runnable poll = this::poll;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs, key) -> {
        if (key != null && (key.startsWith(LOCAL) || key.startsWith("encryption.")
                || key.startsWith(SUPPORT) || InternetRelay.P2P_ONLY_KEY.equals(key)
                || PhoneDirectory.REGISTERED_ORIGIN.equals(key))) refresh();
    };
    private boolean staging;
    private boolean closed;

    ProfileSync(Context context, SharedPreferences state, Handler main, Route route) {
        this.context = context;
        this.state = state;
        this.main = main;
        this.route = route;
        state.registerOnSharedPreferenceChangeListener(listener);
        ProfileMedia.WORKER.execute(() -> {
            for (String slot : SLOTS) {
                if (state.getLong(LOCAL + slot, 0) == 0 && localFile(context, slot).isFile()) {
                    localChanged(state, slot);
                }
            }
        });
        refresh();
    }

    static File localFile(Context context, String slot) {
        return new File(new File(context.getFilesDir(), "profile"), slot.equals("v") ? "video" : "photo.png");
    }

    static void localChanged(SharedPreferences state, String slot) {
        long revision = Math.max(System.currentTimeMillis(), state.getLong(LOCAL + slot, 0) + 1);
        state.edit().putLong(LOCAL + slot, revision).apply();
    }

    void receiveSignal(String peer, String value) {
        if (!state.getBoolean(SUPPORT + peer, false)) {
            state.edit().putBoolean(SUPPORT + peer, true).apply();
        }
        if (PROBE.equals(value)) route.signal(peer, SUPPORTED);
        refresh();
    }

    void refresh() {
        if (closed) return;
        main.removeCallbacks(poll);
        main.post(poll);
    }

    private void poll() {
        main.postDelayed(poll, 30_000);
        if (staging) return;
        long photoRevision = state.getLong(LOCAL + "i", 0);
        long videoRevision = state.getLong(LOCAL + "v", 0);
        if (photoRevision == 0 && videoRevision == 0) return;
        Map<String, ?> all = state.getAll();
        long queued = all.keySet().stream().filter(key -> key.startsWith(MessageService.OUTBOX)).count();
        final String contactPrefix = "contact.";
        probes.keySet().removeIf(peer -> !all.containsKey(contactPrefix + peer));
        for (String key : all.keySet()) {
            if (!key.startsWith(contactPrefix)) continue;
            String peer = key.substring(contactPrefix.length());
            if (!all.containsKey("encryption." + peer) || !route.available(peer)) continue;
            if (!state.getBoolean(SUPPORT + peer, false)) {
                long now = SystemClock.elapsedRealtime();
                if (!probes.containsKey(peer) || now - probes.get(peer) >= 120_000) {
                    if (route.signal(peer, PROBE)) probes.put(peer, now);
                }
                continue;
            }
            if (queued >= 48) continue;
            for (String slot : SLOTS) {
                long revision = slot.equals("i") ? photoRevision : videoRevision;
                if (revision == 0) continue;
                String previous = state.getString(key(OUT, peer, slot), "");
                String id = fileId(previous);
                if (revision == revision(previous) && (id.isEmpty() || all.containsKey(MessageService.OUTBOX + id))) continue;
                File file = localFile(context, slot);
                if (file.length() > ChatContent.FILE_LIMIT && !route.largeVideoAvailable(peer)) continue;
                stage(peer, slot, revision, file);
                return;
            }
        }
    }

    private void stage(String peer, String slot, long revision, File file) {
        staging = true;
        UUID id = UUID.randomUUID();
        ProfileMedia.WORKER.execute(() -> {
            ChatContent result = null;
            String frame = null;
            try {
                ChatContent media = null;
                if (file.isFile()) {
                    boolean video = slot.equals("v");
                    AttachmentFiles.Info info = AttachmentFiles.info(video ? "Profil videosu" : "Profil fotoğrafı.png",
                            video ? "video/unknown" : "image/png");
                    try (FileInputStream input = new FileInputStream(file)) {
                        media = file.length() > ChatContent.FILE_LIMIT && video
                                ? AttachmentFiles.stageP2pVideo(context.getFilesDir(), id.toString(), info, slot, input)
                                : AttachmentFiles.stage(context.getFilesDir(), id.toString(), info, slot, input);
                    }
                    AttachmentFiles.file(context, id.toString(), ".ready").delete();
                    AttachmentFiles.file(context, id.toString(), ".info").delete();
                }
                result = ChatContent.read(ChatContent.profile(slot, revision, media));
                frame = GameStore.createFrame(state, peer, id, result.wire, System.currentTimeMillis());
            } catch (IOException | GeneralSecurityException | RuntimeException failure) {
                Log.w("CloseCellsProfile", "Profile could not be queued", failure);
            }
            ChatContent content = result;
            String packet = frame;
            main.post(() -> finishStage(peer, slot, revision, id.toString(), content, packet));
        });
    }

    private void finishStage(String peer, String slot, long revision, String id, ChatContent content, String frame) {
        staging = false;
        if (closed || frame == null || !state.contains("contact." + peer) || state.getLong(LOCAL + slot, 0) != revision) {
            AttachmentFiles.clean(context, id);
            return;
        }
        String sentKey = key(OUT, peer, slot);
        String old = fileId(state.getString(sentKey, ""));
        SharedPreferences.Editor editor = state.edit().putString(sentKey, revision + "|" + id)
                .putString(MessageService.OUTBOX + id, frame);
        if (content.kind.equals("F")) editor.putString(AttachmentTransfer.OUT + id, AttachmentTransfer.outgoing(peer, content));
        if (!old.isEmpty()) editor.remove(MessageService.OUTBOX + old).remove(AttachmentTransfer.OUT + old);
        if (editor.commit()) {
            if (!old.isEmpty()) AttachmentFiles.clean(context, old);
            MessageService.sendQueued();
            refresh();
        } else {
            AttachmentFiles.clean(context, id);
        }
    }

    static boolean markDelivered(SharedPreferences state, SharedPreferences.Editor editor, MessageLink link) {
        for (String slot : SLOTS) {
            String pref = key(OUT, link.recipient, slot);
            String sent = state.getString(pref, "");
            if (link.id.equals(fileId(sent))) {
                editor.putString(pref, Long.toString(revision(sent)));
                return true;
            }
        }
        return false;
    }

    static boolean isNew(SharedPreferences state, String peer, ChatContent content) {
        if (content == null || content.profileRevision == 0) return false;
        String value = state.getString(key(REMOTE, peer, content.first), "");
        return content.profileRevision > revision(value);
    }

    static void receive(SharedPreferences.Editor editor, MessageLink link, ChatContent content) {
        String id = content.kind.equals("F") ? AttachmentFiles.incomingId(link.sender, link.id) : "";
        editor.putString(key(REMOTE, link.sender, content.first), content.profileRevision + "|" + id);
    }

    static String remoteId(SharedPreferences state, String peer, String slot) {
        return fileId(state.getString(key(REMOTE, peer, slot), ""));
    }

    static void forget(SharedPreferences.Editor editor, String peer) {
        editor.remove(SUPPORT + peer);
        for (String slot : SLOTS) editor.remove(key(REMOTE, peer, slot)).remove(key(OUT, peer, slot));
    }

    void close() {
        closed = true;
        state.unregisterOnSharedPreferenceChangeListener(listener);
        main.removeCallbacks(poll);
    }

    private static String key(String prefix, String peer, String slot) { return prefix + peer + "." + slot; }

    private static long revision(String record) {
        int split = record.indexOf('|');
        try {
            return Long.parseLong(split < 0 ? record : record.substring(0, split));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    private static String fileId(String record) {
        int split = record.indexOf('|');
        if (split < 0) return "";
        String id = record.substring(split + 1);
        return ChatContent.uuid(id) ? id : "";
    }
}
