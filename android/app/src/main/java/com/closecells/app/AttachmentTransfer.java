package com.closecells.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AttachmentTransfer {
    static final String OUT = "attachment.out.";
    private static final String IN = "attachment.in.";
    private static final int BATCH = 12;
    private static final int MAX_INCOMING = 12;
    private static final int VIDEO_WINDOW = 96 * AttachmentWire.DIRECT_BLOCK;
    private static final int VIDEO_SEND_SLICE = 8;
    private static final long VIDEO_BUFFER_RETRY_MS = 40;
    private static final long VIDEO_RETRY_MS = 4_000;

    interface Route {
        boolean direct(String person, String frame);
        void relay(String person, String frame);
        void directProgress(String id);
        boolean videoConnected(String person);
        void videoStatus(String person, String detail);
        boolean finish(String frame, String person, String id, boolean direct);
    }

    private final Context context;
    private final SharedPreferences state;
    private final Handler main;
    private final Route route;
    private final Map<String, Incoming> incoming = new HashMap<>();
    private final Map<String, VideoBurst> videoBursts = new HashMap<>();
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable tick = this::tick;
    private boolean closed;

    private static final class Incoming {
        final MessageLink link;
        final String frame;
        final ChatContent content;
        final String fileId;
        long retry;
        long relayUntil;
        boolean awaitingDirect;
        boolean finishing;
        boolean direct;

        Incoming(MessageLink link, String frame, ChatContent content, boolean direct) {
            this.link = link;
            this.frame = frame;
            this.content = content;
            this.fileId = AttachmentFiles.incomingId(link.sender, link.id);
            this.direct = direct || content.largeVideo();
        }
    }

    AttachmentTransfer(Context context, SharedPreferences state, Handler main, Route route) {
        this.context = context;
        this.state = state;
        this.main = main;
        this.route = route;
        long now = System.currentTimeMillis();
        SharedPreferences.Editor expired = state.edit();
        for (Map.Entry<String, ?> entry : state.getAll().entrySet()) {
            if (!entry.getKey().startsWith(IN) || !(entry.getValue() instanceof String)) continue;
            String id = entry.getKey().substring(IN.length());
            try {
                String[] items = ((String) entry.getValue()).split("\n", 2);
                MessageLink link = MessageLink.read(items[0], now);
                if (items.length != 2 || !id.equals(AttachmentFiles.incomingId(link.sender, link.id))) throw new IOException();
                incoming.put(id, new Incoming(link, items[0], ChatContent.read(items[1]), false));
            } catch (IOException | IllegalArgumentException error) {
                expired.remove(entry.getKey());
            }
        }
        expired.apply();
        schedule();
    }

    static String outgoing(String peer, ChatContent content) {
        return peer + "\n" + content.wire;
    }

    boolean offer(MessageLink link, String frame, ChatContent content, boolean direct) {
        String fileId = AttachmentFiles.incomingId(link.sender, link.id);
        if (incoming.containsKey(fileId)) return true;
        if (incoming.size() >= MAX_INCOMING) return false;
        AttachmentFiles.clean(context, fileId);
        if (!state.edit().putString(IN + fileId, frame + "\n" + content.wire).commit()) return false;
        incoming.put(fileId, new Incoming(link, frame, content, direct));
        schedule();
        return true;
    }

    boolean active() { return !incoming.isEmpty(); }

    boolean complete(MessageLink link, String frame) {
        String fileId = AttachmentFiles.incomingId(link.sender, link.id);
        Incoming item = incoming.get(fileId);
        return item != null && item.frame.equals(frame) && AttachmentFiles.ready(context, fileId) != null;
    }

    void receive(String sender, String frame, boolean direct) throws GeneralSecurityException, IOException {
        AttachmentWire packet = AttachmentWire.read(frame, direct);
        if (packet.type == AttachmentWire.PULL || packet.type == AttachmentWire.WAIT_STORAGE) {
            sendBatch(sender, packet, direct);
            return;
        }
        Incoming item = incoming.get(AttachmentFiles.incomingId(sender, packet.id));
        if (item == null || item.finishing || packet.largeVideo != item.content.largeVideo()
                || !item.link.sender.equals(sender) || !packet.authentic(item.content.key)
                || packet.offset > item.content.length - packet.data.length) return;
        File part = AttachmentFiles.file(context, item.fileId, ".part");
        try (RandomAccessFile target = new RandomAccessFile(part, "rw")) {
            if (target.length() != packet.offset) return;
            target.seek(packet.offset);
            target.write(packet.data);
            if (target.length() == item.content.length || packet.type == AttachmentWire.LAST) item.retry = 0;
            else item.retry = SystemClock.elapsedRealtime() + VIDEO_RETRY_MS;
            if (item.content.largeVideo() && item.retry == 0) {
                route.videoStatus(sender, videoProgress("Video alınıyor", target.length(), item.content.length));
            }
        }
        item.direct = direct;
        item.awaitingDirect = direct && item.retry != 0;
        if (direct) item.relayUntil = 0;
        if (item.retry == 0) schedule();
    }

    private void sendBatch(String sender, AttachmentWire packet, boolean direct)
            throws IOException, GeneralSecurityException {
        String saved = state.getString(OUT + packet.id, "");
        String[] items = saved.split("\n", 2);
        if (items.length != 2 || !items[0].equals(sender)) return;
        MessageLink link = MessageLink.read(state.getString(MessageService.OUTBOX + packet.id, ""),
                System.currentTimeMillis());
        if (!link.recipient.equals(sender)) return;
        ChatContent content = ChatContent.read(items[1]);
        if (packet.largeVideo != content.largeVideo() || packet.largeVideo != link.p2pVideo
                || !packet.authentic(content.key) || packet.offset > content.length) return;
        if (packet.largeVideo) {
            if (direct && route.videoConnected(sender)) sendVideoBurst(sender, packet, content);
            return;
        }
        if (packet.offset == content.length) return;
        File sealed = AttachmentFiles.file(context, packet.id, ".sealed");
        try (RandomAccessFile source = new RandomAccessFile(sealed, "r")) {
            if (source.length() != content.length) return;
            if (direct) route.directProgress(packet.id);
            long offset = packet.offset;
            for (int i = 0; i < BATCH && offset < content.length; i++) {
                int count = (int) Math.min(content.length - offset,
                        direct ? AttachmentWire.DIRECT_BLOCK : AttachmentWire.RELAY_BLOCK);
                byte[] bytes = new byte[count];
                source.seek(offset);
                source.readFully(bytes);
                int type = i == BATCH - 1 || offset + count == content.length ? AttachmentWire.LAST : AttachmentWire.DATA;
                if (direct && !route.direct(sender, AttachmentWire.pack(packet.id, type, offset, bytes, content.key, false))) {
                    direct = false;
                    bytes = Arrays.copyOf(bytes, Math.min(count, AttachmentWire.RELAY_BLOCK));
                    count = bytes.length;
                    type = i == BATCH - 1 || offset + count == content.length ? AttachmentWire.LAST : AttachmentWire.DATA;
                }
                if (!direct) route.relay(sender, AttachmentWire.pack(packet.id, type, offset, bytes, content.key, false));
                offset += count;
            }
        }
    }

    private void sendVideoBurst(String sender, AttachmentWire request, ChatContent content) {
        VideoBurst previous = videoBursts.remove(request.id);
        if (previous != null) main.removeCallbacks(previous);
        route.directProgress(request.id);
        if (request.type == AttachmentWire.WAIT_STORAGE) {
            route.videoStatus(sender, "Video bekliyor · Karşı telefonda boş alan yetersiz");
        } else if (request.offset < content.length) {
            route.videoStatus(sender, videoProgress("Video gönderiliyor", request.offset, content.length));
            VideoBurst burst = new VideoBurst(sender, request.id, content, request.offset);
            videoBursts.put(request.id, burst);
            main.post(burst);
        }
    }

    private final class VideoBurst implements Runnable {
        private final String peer;
        private final String id;
        private final ChatContent content;
        private final long end;
        private long offset;
        private long blockedUntil;

        VideoBurst(String peer, String id, ChatContent content, long offset) {
            this.peer = peer;
            this.id = id;
            this.content = content;
            this.offset = offset;
            end = offset + Math.min(VIDEO_WINDOW, content.length - offset);
        }

        @Override public void run() {
            if (videoBursts.get(id) != this) return;
            if (!route.videoConnected(peer) || !state.contains(MessageService.OUTBOX + id)) {
                videoBursts.remove(id);
                return;
            }
            try (RandomAccessFile source = new RandomAccessFile(AttachmentFiles.file(context, id, ".sealed"), "r")) {
                if (source.length() != content.length) throw new IOException("Video eksik.");
                source.seek(offset);
                for (int i = 0; i < VIDEO_SEND_SLICE && offset < end; i++) {
                    int count = (int) Math.min(end - offset, AttachmentWire.DIRECT_BLOCK);
                    byte[] bytes = new byte[count];
                    source.readFully(bytes);
                    int type = offset + count == end ? AttachmentWire.LAST : AttachmentWire.DATA;
                    if (!route.direct(peer, AttachmentWire.pack(id, type, offset, bytes, content.key, true))) {
                        long now = SystemClock.elapsedRealtime();
                        if (blockedUntil == 0) blockedUntil = now + VIDEO_RETRY_MS;
                        if (now < blockedUntil) main.postDelayed(this, VIDEO_BUFFER_RETRY_MS);
                        else videoBursts.remove(id);
                        return;
                    }
                    offset += count;
                    blockedUntil = 0;
                }
            } catch (IOException | GeneralSecurityException failure) {
                videoBursts.remove(id);
                route.videoStatus(peer, "Video gönderilemedi · Kaynak dosya okunamadı");
                return;
            }
            if (offset < end) main.postDelayed(this, 1);
            else videoBursts.remove(id);
        }
    }

    private static String videoProgress(String action, long transferred, long total) {
        return action + " · %" + (int) Math.min(100, 100.0 * transferred / total);
    }

    private void schedule() {
        main.removeCallbacks(tick);
        if (!incoming.isEmpty()) main.post(tick);
    }

    private void tick() {
        long now = System.currentTimeMillis();
        long elapsed = SystemClock.elapsedRealtime();
        for (Incoming item : incoming.values().toArray(new Incoming[0])) {
            String id = item.link.id;
            if (item.finishing) continue;
            if (!state.contains("contact." + item.link.sender) || item.link.createdAt <= now - MessageLink.LIFETIME) {
                forget(item);
                AttachmentFiles.clean(context, item.fileId);
                continue;
            }
            if (item.content.profileRevision != 0 && !ProfileSync.isNew(state, item.link.sender, item.content)) {
                forget(item);
                if (item.fileId.equals(ProfileSync.remoteId(state, item.link.sender, item.content.first))) {
                    AttachmentFiles.file(context, item.fileId, ".part").delete();
                } else {
                    AttachmentFiles.clean(context, item.fileId);
                }
                continue;
            }
            if (item.retry > elapsed) continue;
            File part = AttachmentFiles.file(context, item.fileId, ".part");
            long received = part.length();
            boolean ready = AttachmentFiles.ready(context, item.fileId) != null;
            if (item.content.largeVideo() && !ready && !hasSpaceForLargeVideo(item.content.length, received)) {
                route.videoStatus(item.link.sender, "Video bekliyor · Bu telefonda boş alan yetersiz");
                try {
                    route.direct(item.link.sender, AttachmentWire.pack(id, AttachmentWire.WAIT_STORAGE, received,
                            new byte[0], item.content.key, true));
                } catch (GeneralSecurityException invalid) {
                    forget(item);
                    AttachmentFiles.clean(context, item.fileId);
                }
                item.retry = elapsed + VIDEO_RETRY_MS;
                continue;
            }
            if (ready || received == item.content.length) {
                verify(item);
                continue;
            }
            try {
                String pull = AttachmentWire.pack(id, AttachmentWire.PULL, received, new byte[0],
                        item.content.key, item.content.largeVideo());
                if (item.content.largeVideo()) {
                    item.awaitingDirect = route.direct(item.link.sender, pull);
                    if (!item.awaitingDirect) {
                        route.videoStatus(item.link.sender, "Video bekliyor · Sadece P2P bağlantısı gerekli");
                    }
                    item.retry = elapsed + VIDEO_RETRY_MS;
                    continue;
                }
                if (item.awaitingDirect) item.relayUntil = elapsed + 30_000;
                item.awaitingDirect = elapsed >= item.relayUntil && route.direct(item.link.sender, pull);
                if (item.awaitingDirect) {
                    item.retry = elapsed + 4_000;
                } else {
                    route.relay(item.link.sender, pull);
                    item.retry = elapsed + 10_000;
                }
            } catch (GeneralSecurityException invalid) {
                forget(item);
                AttachmentFiles.clean(context, item.fileId);
            }
        }
        if (!incoming.isEmpty()) main.postDelayed(tick, 650);
    }

    private boolean hasSpaceForLargeVideo(long length, long received) {
        // The encrypted partial remains available while the verified video is written.
        long free = context.getFilesDir().getUsableSpace();
        return free >= length && free - length >= length - received;
    }

    private void verify(Incoming item) {
        item.finishing = true;
        if (item.content.largeVideo()) route.videoStatus(item.link.sender, "Video doğrulanıyor");
        String id = item.link.id;
        worker.execute(() -> {
            boolean success = false;
            boolean corrupt = false;
            try {
                if (AttachmentFiles.ready(context, item.fileId) == null) AttachmentFiles.finish(context.getFilesDir(), item.fileId, id, item.content);
                success = true;
            } catch (GeneralSecurityException badTag) {
                corrupt = true;
            } catch (IOException failure) {
                // Keep encrypted data for a later retry if storage is temporarily unavailable.
            }
            boolean verified = success;
            boolean invalid = corrupt;
            main.post(() -> {
                if (closed) return;
                item.finishing = false;
                if (!state.contains("contact." + item.link.sender) || invalid) {
                    forget(item);
                    AttachmentFiles.clean(context, item.fileId);
                } else if (verified && route.finish(item.frame, item.link.sender, id, item.direct)) {
                    forget(item);
                    AttachmentFiles.file(context, item.fileId, ".part").delete();
                    if (item.content.largeVideo()) route.videoStatus(item.link.sender, "Video alındı · P2P");
                } else {
                    item.retry = SystemClock.elapsedRealtime() + 10_000;
                }
            });
        });
    }

    private void forget(Incoming item) {
        if (state.edit().remove(IN + item.fileId).commit()) incoming.remove(item.fileId);
    }

    void close() {
        closed = true;
        main.removeCallbacks(tick);
        for (VideoBurst burst : videoBursts.values()) main.removeCallbacks(burst);
        videoBursts.clear();
        worker.shutdown();
    }
}
