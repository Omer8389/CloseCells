package com.closecells.app;

import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.PublicKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;

final class GroupChat {
    private static final String ROOM = "group.room.";
    private static final String PART = "group.invite.";
    static final String OUTBOX = "group.outbox.";
    static final String DEFERRED = "group.waiting.";
    static final int MAX_MEMBERS = 16;
    private static final int CHUNK = 310;
    private static final int MAX_PARTS = 64;
    private static final int MAX_MANIFEST_BYTES = 20_000;
    private static final int MAX_QUEUED = 1200;
    private static final int MAX_WAITING = 80;

    private GroupChat() {}

    record Member(String name, String signing, String encryption) {
        PublicKey signingKey() throws GeneralSecurityException {
            return decodeKey("EC", signing);
        }

        PublicKey encryptionKey() throws GeneralSecurityException {
            return decodeKey("RSA", encryption);
        }

        JSONObject wire() throws JSONException {
            return new JSONObject().put("name", name).put("signing", signing).put("encryption", encryption);
        }
    }

    record Room(String id, String title, String owner, String origin, Map<String, Member> members) {
        JSONObject manifest() throws JSONException {
            JSONArray list = new JSONArray();
            for (Member member : members.values()) list.put(member.wire());
            return new JSONObject().put("title", title).put("owner", owner).put("members", list);
        }

        void save(SharedPreferences.Editor editor) throws JSONException {
            JSONObject list = new JSONObject();
            for (var entry : members.entrySet()) list.put(entry.getKey(), entry.getValue().wire());
            editor.putString(ROOM + id, new JSONObject().put("title", title).put("owner", owner)
                    .put("origin", origin).put("members", list).toString());
        }
    }

    record Batch(Room room, String message, String id, long time, Map<String, String> packets) {
        void save(SharedPreferences state) throws IOException, JSONException {
            if (!available(state, room.origin())) throw new IOException("Grup sohbeti için HTTPS yolunu aç.");
            long queued = state.getAll().keySet().stream().filter(key -> key.startsWith(OUTBOX)).count();
            if (queued + packets.size() > MAX_QUEUED) {
                throw new IOException("Grup gönderimleri bekliyor. Biraz sonra tekrar dene.");
            }
            SharedPreferences.Editor editor = state.edit();
            if (message == null) room.save(editor);
            else ChatHistory.append(state, editor, room.id(), message, true, id, time, null, null);
            String prefix = room.id() + (message == null ? "\nI\n" : "\nM\n");
            packets.forEach((key, frame) -> editor.putString(key, prefix + frame));
            if (!editor.commit()) throw new IOException("Cihaza kayıt yapılamadı.");
        }
    }

    record Incoming(String roomId, boolean message, boolean created) {}

    static final class AwaitingInvite extends IOException {}

    static boolean available(SharedPreferences state, String origin) {
        return InternetRelay.enabled(state) && InternetRelay.origin(state).equals(origin)
                && !state.getString(InternetRelay.ACCESS_KEY, "").isEmpty();
    }

    static boolean exists(SharedPreferences state, String id) {
        return id != null && state.contains(ROOM + id);
    }

    static Room get(SharedPreferences state, String id) {
        String saved = state.getString(ROOM + id, "");
        if (saved.isEmpty()) return null;
        try {
            JSONObject value = new JSONObject(saved);
            JSONObject cards = value.getJSONObject("members");
            Map<String, Member> members = new LinkedHashMap<>();
            for (var keys = cards.keys(); keys.hasNext();) {
                String key = keys.next();
                members.put(key, readMember(cards.getJSONObject(key)));
            }
            return new Room(id, value.getString("title"), value.getString("owner"),
                    value.getString("origin"), Collections.unmodifiableMap(members));
        } catch (JSONException invalid) {
            return null;
        }
    }

    static String title(SharedPreferences state, String room) {
        Room saved = get(state, room);
        return saved == null ? "" : saved.title();
    }

    static List<String> rooms(SharedPreferences state) {
        List<String> result = new ArrayList<>();
        for (String key : state.getAll().keySet()) {
            if (key.startsWith(ROOM)) result.add(key.substring(ROOM.length()));
        }
        return result;
    }

    static boolean eligible(SharedPreferences state, String peer) {
        return state.contains("contact." + peer) && state.contains("signing." + peer)
                && state.contains("encryption." + peer);
    }

    static Member member(SharedPreferences state, String peer) {
        String origin = InternetRelay.origin(state);
        for (String id : rooms(state)) {
            Room room = get(state, id);
            if (room != null && origin.equals(room.origin()) && room.members().containsKey(peer)) {
                return room.members().get(peer);
            }
        }
        return null;
    }

    static Batch create(SharedPreferences state, String title, List<String> contacts)
            throws IOException, GeneralSecurityException, JSONException {
        String origin = InternetRelay.origin(state);
        if (!available(state, origin)) throw new IOException("Grup oluşturmak için aile anahtarıyla HTTPS yolunu aç.");
        if (!PairingLink.validName(title)) throw new IOException("Geçerli bir grup adı gir.");
        if (contacts.isEmpty() || contacts.size() >= MAX_MEMBERS) {
            throw new IOException("1 ile " + (MAX_MEMBERS - 1) + " arasında kişi seç.");
        }
        KeyPair identity = DeviceKeys.identity();
        String owner = PairingLink.fingerprint(identity.getPublic());
        String name = state.getString("profile-name", "");
        if (!PairingLink.validName(name)) throw new IOException("Önce Ayarlar’dan görünen adını kaydet.");
        Map<String, Member> members = new LinkedHashMap<>();
        members.put(owner, new Member(name, encode(identity.getPublic().getEncoded()),
                encode(DeviceKeys.messageKeys().getPublic().getEncoded())));
        for (String peer : contacts) {
            Member member = new Member(state.getString("contact." + peer, ""),
                    state.getString("signing." + peer, ""), state.getString("encryption." + peer, ""));
            if (!eligible(state, peer) || !peer.equals(validate(member)) || members.putIfAbsent(peer, member) != null) {
                throw new IOException("Grup üyelerinden biriyle yeniden eşleşmen gerekiyor.");
            }
        }
        Room room = new Room(UUID.randomUUID().toString(), title, owner, origin, members);
        List<String> fragments = invitations(room);
        long now = System.currentTimeMillis();
        Map<String, String> packets = new LinkedHashMap<>();
        for (String peer : contacts) {
            PublicKey key = members.get(peer).encryptionKey();
            for (String fragment : fragments) {
                queue(packets, peer, UUID.randomUUID(), fragment, identity, key, now);
            }
        }
        return new Batch(room, null, null, now, packets);
    }

    static Batch send(SharedPreferences state, Room room, String text)
            throws IOException, GeneralSecurityException {
        if (!available(state, room.origin())) throw new IOException("Grup sohbeti için bu grubun HTTPS aktarıcısına bağlan.");
        if (text.trim().isEmpty() || text.getBytes(StandardCharsets.UTF_8).length > MessageLink.MAX_BYTES) {
            throw new IOException("En fazla " + MessageLink.MAX_BYTES + " baytlık bir mesaj yaz.");
        }
        KeyPair identity = DeviceKeys.identity();
        String me = PairingLink.fingerprint(identity.getPublic());
        if (!room.members().containsKey(me)) throw new IOException("Grup üyeliğin bulunamadı.");
        UUID id = UUID.randomUUID();
        long now = System.currentTimeMillis();
        String wire = "M|" + room.id() + "|" + text;
        Map<String, String> packets = new LinkedHashMap<>();
        for (var entry : room.members().entrySet()) {
            if (!me.equals(entry.getKey())) {
                queue(packets, entry.getKey(), id, wire, identity, entry.getValue().encryptionKey(), now);
            }
        }
        return new Batch(room, text, id.toString(), now, packets);
    }

    private static List<String> invitations(Room room) throws IOException, JSONException {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (DeflaterOutputStream stream = new DeflaterOutputStream(compressed)) {
            stream.write(room.manifest().toString().getBytes(StandardCharsets.UTF_8));
        }
        String manifest = Base64.getUrlEncoder().withoutPadding().encodeToString(compressed.toByteArray());
        int count = (manifest.length() + CHUNK - 1) / CHUNK;
        if (count > MAX_PARTS) throw new IOException("Grup daveti çok büyük.");
        List<String> fragments = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            int start = index * CHUNK;
            fragments.add("I|" + room.id() + "|" + index + "|" + count + "|"
                    + manifest.substring(start, Math.min(start + CHUNK, manifest.length())));
        }
        return fragments;
    }

    private static void queue(Map<String, String> packets, String peer, UUID id, String wire, KeyPair identity,
                              PublicKey key, long now) throws IOException, GeneralSecurityException {
        String frame = MessageLink.createGroup(wire, id, identity, peer, key, now);
        if (frame.length() > 1200) throw new IOException("Grup paketi aktarıcı sınırını aşıyor.");
        packets.put(packetKey(id.toString(), peer), frame);
    }

    static String packetKey(String id, String peer) {
        return OUTBOX + id + "." + peer;
    }

    static boolean hasPending(SharedPreferences state, String id, String except) {
        String prefix = OUTBOX + id + ".";
        return state.getAll().keySet().stream().anyMatch(key -> key.startsWith(prefix) && !key.equals(except));
    }

    static Incoming receive(SharedPreferences state, SharedPreferences.Editor editor, MessageLink link, String wire,
                            String self) throws IOException, GeneralSecurityException, JSONException {
        String[] fields = wire.split("\\|", 3);
        if (fields.length != 3 || !ChatContent.uuid(fields[1])) throw new IOException("Geçersiz grup paketi.");
        String id = fields[1];
        if ("I".equals(fields[0])) return receiveInvite(state, editor, link, id, fields[2], self);
        if (!"M".equals(fields[0]) || fields[2].trim().isEmpty()
                || fields[2].getBytes(StandardCharsets.UTF_8).length > MessageLink.MAX_BYTES) {
            throw new IOException("Geçersiz grup mesajı.");
        }
        Room room = get(state, id);
        if (room == null) throw new AwaitingInvite();
        Member sender = room.members().get(link.sender);
        if (!room.origin().equals(InternetRelay.origin(state)) || sender == null || !room.members().containsKey(self)) {
            throw new IOException("Grup üyeliği eşleşmedi.");
        }
        ChatHistory.append(state, editor, id, fields[2], false, link.id, link.createdAt, null, sender.name());
        return new Incoming(id, true, false);
    }

    private static Incoming receiveInvite(SharedPreferences state, SharedPreferences.Editor editor, MessageLink link,
                                          String id, String body, String self)
            throws IOException, GeneralSecurityException, JSONException {
        if (!eligible(state, link.sender)) throw new IOException("Grup daveti eşleşmedi.");
        Room existing = get(state, id);
        if (existing != null) {
            if (!existing.owner().equals(link.sender)) throw new IOException("Grup sahibi eşleşmedi.");
            return new Incoming(id, false, false);
        }
        String[] fields = body.split("\\|", 3);
        if (fields.length != 3 || !fields[0].matches("[0-9]{1,2}") || !fields[1].matches("[0-9]{1,2}")
                || !fields[2].matches("[A-Za-z0-9_-]{1," + CHUNK + "}")) {
            throw new IOException("Geçersiz davet parçası.");
        }
        int index = Integer.parseInt(fields[0]);
        int count = Integer.parseInt(fields[1]);
        if (count < 1 || count > MAX_PARTS || index >= count || (index + 1 < count && fields[2].length() != CHUNK)) {
            throw new IOException("Geçersiz grup daveti boyutu.");
        }
        String origin = InternetRelay.origin(state);
        String key = PART + link.sender + "." + id;
        JSONObject partial = new JSONObject(state.getString(key, "{}"));
        pruneInvites(state, editor);
        if (!origin.equals(partial.optString("origin")) || partial.optLong("time") != link.createdAt) {
            partial = new JSONObject().put("origin", origin).put("time", link.createdAt).put("count", count)
                    .put("parts", new JSONObject());
        }
        JSONObject chunks = partial.getJSONObject("parts");
        String position = Integer.toString(index);
        if (partial.getInt("count") != count || (chunks.has(position) && !fields[2].equals(chunks.getString(position)))) {
            throw new IOException("Grup daveti parçaları eşleşmedi.");
        }
        chunks.put(position, fields[2]);
        if (chunks.length() < count) {
            editor.putString(key, partial.toString());
            return new Incoming(id, false, false);
        }
        StringBuilder manifest = new StringBuilder();
        for (int number = 0; number < count; number++) manifest.append(chunks.getString(Integer.toString(number)));
        Room room = readManifest(state, inflateManifest(manifest.toString()), origin, id, link.sender, self);
        room.save(editor);
        editor.remove(key);
        return new Incoming(id, false, true);
    }

    private static JSONObject inflateManifest(String manifest) throws IOException, JSONException {
        byte[] compressed = Base64.getUrlDecoder().decode(manifest);
        try (InflaterInputStream stream = new InflaterInputStream(new ByteArrayInputStream(compressed))) {
            ByteArrayOutputStream plain = new ByteArrayOutputStream();
            byte[] buffer = new byte[1024];
            for (int read; (read = stream.read(buffer)) != -1;) {
                if (plain.size() + read > MAX_MANIFEST_BYTES) throw new IOException("Grup daveti çok büyük.");
                plain.write(buffer, 0, read);
            }
            return new JSONObject(new String(plain.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private static void pruneInvites(SharedPreferences state, SharedPreferences.Editor editor) {
        long expired = System.currentTimeMillis() - MessageLink.LIFETIME;
        state.getAll().forEach((key, value) -> {
            if (!key.startsWith(PART) || !(value instanceof String)) return;
            try {
                if (new JSONObject((String) value).optLong("time") <= expired) editor.remove(key);
            } catch (JSONException invalid) {
                editor.remove(key);
            }
        });
    }

    private static Room readManifest(SharedPreferences state, JSONObject manifest, String origin, String id,
                                     String owner, String self)
            throws IOException, GeneralSecurityException, JSONException {
        String title = manifest.getString("title");
        JSONArray list = manifest.getJSONArray("members");
        if (!PairingLink.validName(title) || !owner.equals(manifest.getString("owner"))
                || list.length() < 2 || list.length() > MAX_MEMBERS) throw new IOException("Geçersiz grup daveti.");
        Map<String, Member> members = new LinkedHashMap<>();
        for (int index = 0; index < list.length(); index++) {
            Member member = readMember(list.getJSONObject(index));
            String peer = validate(member);
            String knownSigning = state.getString("signing." + peer, member.signing());
            String knownEncryption = state.getString("encryption." + peer, member.encryption());
            if (peer.equals(self)) knownEncryption = encode(DeviceKeys.messageKeys().getPublic().getEncoded());
            if (!knownSigning.equals(member.signing()) || !knownEncryption.equals(member.encryption())
                    || members.putIfAbsent(peer, member) != null) throw new IOException("Grup üyesi doğrulanamadı.");
        }
        if (!members.containsKey(owner) || !members.containsKey(self)) throw new IOException("Grup üyesi eksik.");
        return new Room(id, title, owner, origin, members);
    }

    private static Member readMember(JSONObject value) throws JSONException {
        return new Member(value.getString("name"), value.getString("signing"), value.getString("encryption"));
    }

    private static String validate(Member member) throws GeneralSecurityException, IOException {
        if (!PairingLink.validName(member.name()) || member.signing().length() > 140 || member.encryption().length() > 450
                || !(member.encryptionKey() instanceof RSAPublicKey rsa) || rsa.getModulus().bitLength() != 2048
                || !rsa.getPublicExponent().equals(java.math.BigInteger.valueOf(65537))) {
            throw new IOException("Geçersiz grup üyesi.");
        }
        return PairingLink.fingerprint(member.signingKey());
    }

    private static String encode(byte[] encoded) {
        return Base64.getEncoder().encodeToString(encoded);
    }

    private static PublicKey decodeKey(String algorithm, String encoded) throws GeneralSecurityException {
        return KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(encoded)));
    }

    static boolean defer(SharedPreferences state, MessageLink link, String frame) {
        String key = DEFERRED + link.sender + "." + link.id;
        String payload = InternetRelay.origin(state) + "\n" + frame;
        if (payload.equals(state.getString(key, ""))) return true;
        SharedPreferences.Editor editor = state.edit();
        List<String> existing = new ArrayList<>();
        for (var item : state.getAll().entrySet()) {
            if (item.getKey().startsWith(DEFERRED) && item.getValue() instanceof String) existing.add(item.getKey());
        }
        if (existing.size() >= MAX_WAITING) {
            String oldest = null;
            long oldestTime = Long.MAX_VALUE;
            for (String name : existing) {
                long time = state.getLong(name + ".time", 0);
                if (time >= oldestTime) continue;
                oldestTime = time;
                oldest = name;
            }
            if (oldest != null) editor.remove(oldest).remove(oldest + ".time");
        }
        return editor.putString(key, payload).putLong(key + ".time", System.currentTimeMillis()).commit();
    }
}
