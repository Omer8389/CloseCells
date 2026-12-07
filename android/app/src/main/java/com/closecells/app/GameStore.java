package com.closecells.app;

import android.content.SharedPreferences;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

final class GameStore {
    static final long CHAT_LIFETIME = 60_000L;
    private static final String PREFIX = "boardgame.";
    private static final String CHAT_OUTBOX = "boardgame-chat-expiry.";
    private static final int MAX_CHAT = 80;

    // Leave an out-of-order frame unacknowledged so both transports can retry it.
    static final class AwaitingPrevious extends IOException {}

    record Chat(boolean outgoing, String text, long expiresAt) {}
    record SavedGame(String id, GameEvent.Kind kind, long created) {}
    record PendingInvite(String peer, String id, GameEvent.Kind kind, long created) {}

    private static String key(String peer, String id) { return PREFIX + peer + "." + id; }

    static GameMatch read(SharedPreferences state, String peer, String id) throws IOException {
        String saved = state.getString(key(peer, id), "");
        if (saved.isEmpty()) return null;
        String[] fields = saved.split("\\|", 3);
        if (fields.length != 3) throw new IOException("Oyun kaydı okunamadı.");
        return GameMatch.restore(GameEvent.Kind.valueOf(fields[0]), fields[1].equals("+"), fields[2]);
    }

    static List<SavedGame> games(SharedPreferences state, String peer) {
        String prefix = PREFIX + peer + ".";
        List<SavedGame> games = new ArrayList<>();
        state.getAll().forEach((name, value) -> {
            if (!name.startsWith(prefix) || !(value instanceof String)) return;
            String id = name.substring(prefix.length());
            if (!ChatContent.uuid(id)) return;
            String saved = (String) value;
            int separator = saved.indexOf('|');
            if (separator < 0) return;
            GameEvent.Kind kind = GameEvent.Kind.valueOf(saved.substring(0, separator));
            games.add(new SavedGame(id, kind, state.getLong(name + ".created", 0)));
        });
        games.sort(Comparator.comparingLong(SavedGame::created).reversed());
        return games;
    }

    static List<PendingInvite> pendingInvites(Map<String, ?> values) {
        List<PendingInvite> invites = new ArrayList<>();
        values.forEach((name, value) -> {
            if (!name.startsWith(PREFIX) || !(value instanceof String saved) || !saved.endsWith("|-|")) return;
            int separator = name.lastIndexOf('.');
            if (separator <= PREFIX.length()) return;
            String id = name.substring(separator + 1);
            String peer = name.substring(PREFIX.length(), separator);
            if (!ChatContent.uuid(id) || !(values.get("contact." + peer) instanceof String contact)
                    || contact.isEmpty()) return;
            try {
                GameEvent.Kind kind = GameEvent.Kind.valueOf(saved.substring(0, saved.length() - 3));
                long created = values.get(name + ".created") instanceof Long time ? time : 0L;
                invites.add(new PendingInvite(peer, id, kind, created));
            } catch (IllegalArgumentException ignored) {
                // Leave an invalid saved game out of the home screen.
            }
        });
        invites.sort(Comparator.comparingLong(PendingInvite::created).reversed().thenComparing(PendingInvite::id));
        return invites;
    }

    static void forget(SharedPreferences state, SharedPreferences.Editor editor, String peer) {
        String prefix = PREFIX + peer + ".";
        for (String name : state.getAll().keySet()) if (name.startsWith(prefix)) editor.remove(name);
    }

    static FleetBoard fleet(SharedPreferences state, String peer, String id) {
        return FleetBoard.read(state.getString(key(peer, id) + ".fleet", ""));
    }

    static boolean saveFleet(SharedPreferences state, String peer, String id, FleetBoard fleet) {
        return state.edit().putString(key(peer, id) + ".fleet", fleet.encode()).commit();
    }

    static List<Chat> chats(SharedPreferences state, String peer, String id, long now) {
        List<Chat> messages = new ArrayList<>();
        String saved = state.getString(key(peer, id) + ".chat", "");
        for (String entry : saved.split("\n")) {
            long deadline = chatDeadline(entry);
            if (deadline <= now) continue;
            try {
                String encoded = entry.substring(entry.indexOf(':') + 1);
                String text = new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
                messages.add(new Chat(entry.charAt(0) == '+', text, deadline));
            } catch (IllegalArgumentException invalid) {
                // An invalid stored row must not block the rest of the chat.
            }
        }
        return messages;
    }

    private static long chatDeadline(String entry) {
        int separator = entry.indexOf(':');
        if (separator < 2 || (entry.charAt(0) != '+' && entry.charAt(0) != '-')) return 0;
        try { return Long.parseLong(entry.substring(1, separator)); }
        catch (NumberFormatException invalid) { return 0; }
    }

    static void trackOutgoingChat(SharedPreferences.Editor editor, String messageId, long sentAt) {
        editor.putLong(CHAT_OUTBOX + messageId, sentAt + CHAT_LIFETIME);
    }

    static boolean outgoingChatExpired(SharedPreferences state, String messageId, long now) {
        return state.getLong(CHAT_OUTBOX + messageId, Long.MAX_VALUE) <= now;
    }

    static void clearOutgoingChat(SharedPreferences.Editor editor, String messageId) {
        editor.remove(CHAT_OUTBOX + messageId);
    }

    static long purgeExpiredChat(SharedPreferences state, long now) {
        Map<String, ?> values = state.getAll();
        SharedPreferences.Editor editor = state.edit();
        long next = Long.MAX_VALUE;
        boolean changed = false;
        for (Map.Entry<String, ?> item : values.entrySet()) {
            String name = item.getKey();
            if (name.startsWith(CHAT_OUTBOX) && item.getValue() instanceof Long deadline) {
                String outbox = MessageService.OUTBOX + name.substring(CHAT_OUTBOX.length());
                if (!values.containsKey(outbox) || deadline <= now) {
                    editor.remove(name).remove(outbox);
                    changed = true;
                } else {
                    next = Math.min(next, deadline);
                }
            } else if (name.startsWith(PREFIX) && name.endsWith(".chat") && item.getValue() instanceof String saved) {
                StringBuilder active = new StringBuilder();
                for (String row : saved.split("\n")) {
                    long deadline = chatDeadline(row);
                    if (deadline <= now) continue;
                    active.append(row).append('\n');
                    next = Math.min(next, deadline);
                }
                if (!saved.contentEquals(active)) {
                    if (active.length() == 0) editor.remove(name);
                    else editor.putString(name, active.toString());
                    changed = true;
                }
            }
        }
        if (changed) editor.apply();
        return next;
    }

    static boolean apply(SharedPreferences state, SharedPreferences.Editor editor, String peer,
                         GameEvent event, boolean outgoing, long createdAt, long now)
            throws IOException, GeneralSecurityException {
        long deadline = Math.min(createdAt, now) + CHAT_LIFETIME;
        if (event.action() == 'T' && deadline <= now) return false;
        String key = key(peer, event.id());
        GameMatch match = read(state, peer, event.id());
        if (event.action() == 'I') {
            if (match != null) return false;
            save(editor, key, new GameMatch(event.kind(), outgoing));
            editor.putLong(key + ".created", now);
            return true;
        }
        if (match == null) throw new AwaitingPrevious();
        if (event.kind() != match.kind) throw new IOException("Oyun türü uyuşmuyor.");
        if (event.action() == 'X') {
            if (outgoing && !match.canEnd()) throw new IOException("Oyun zaten sona erdi.");
            if (!match.ended()) {
                match.end();
                save(editor, key, match);
            }
            return false;
        }
        if (event.action() == 'T') {
            if (outgoing && match.ended()) throw new IOException("Oyun sonlandırıldı.");
            appendChat(state, editor, key, event.value(), outgoing, now, deadline);
            return false;
        }
        if (match.ended()) return false;
        if (event.sequence() > match.sequence) throw new AwaitingPrevious();
        if (event.sequence() < match.sequence) return false;
        if (outgoing && event.action() == 'R' && fleet(state, peer, event.id()).placed() != FleetBoard.LENGTHS.length) {
            throw new IOException("Bütün gemilerini yerleştir.");
        }

        int actor = outgoing ? match.local : -match.local;
        match.apply(actor, event.action(), event.value());
        if (!outgoing && event.action() == 'F') {
            int shot = match.pendingShot;
            int result = fleet(state, peer, event.id()).resultAt(shot, match.firedBy(actor));
            GameEvent reply = new GameEvent(event.id(), event.kind(), 'H', match.sequence, Integer.toString(result));
            UUID id = UUID.randomUUID();
            String frame = createFrame(state, peer, id, reply.wire(), now);
            match.apply(match.local, 'H', reply.value());
            editor.putString(MessageService.OUTBOX + id, frame);
        }
        save(editor, key, match);
        return false;
    }

    private static void save(SharedPreferences.Editor editor, String key, GameMatch match) {
        String role = match.local == GameBoard.FIRST ? "+" : "-";
        editor.putString(key, match.kind.name() + "|" + role + "|" + match.history);
    }

    private static void appendChat(SharedPreferences state, SharedPreferences.Editor editor,
                                   String key, String encoded, boolean outgoing, long now, long deadline) {
        String chatKey = key + ".chat";
        String[] entries = state.getString(chatKey, "").split("\n");
        StringBuilder next = new StringBuilder();
        for (int index = Math.max(0, entries.length - MAX_CHAT + 1); index < entries.length; index++) {
            if (chatDeadline(entries[index]) > now) next.append(entries[index]).append('\n');
        }
        next.append(outgoing ? '+' : '-').append(deadline).append(':').append(encoded).append('\n');
        editor.putString(chatKey, next.toString());
    }

    static String createFrame(SharedPreferences state, String peer, UUID id, String wire, long now)
            throws IOException, GeneralSecurityException {
        byte[] encryption = Base64.getDecoder().decode(state.getString("encryption." + peer, ""));
        return MessageLink.createStructured(wire, id, DeviceKeys.identity(), peer,
                KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(encryption)), now);
    }
}
