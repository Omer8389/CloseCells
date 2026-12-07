package com.closecells.app;

import android.content.SharedPreferences;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

final class ManualConnections {
    private static final String OUTGOING = "outgoing-invitation";
    private final SharedPreferences state;
    private final Map<String, DirectInvite> waiting = new LinkedHashMap<>();
    private DirectInvite offer;
    private Prepared prepared;
    final PeerTransport transport;

    static final class Prepared {
        final String wire;
        final boolean answer;
        final String peer;
        final String id;
        final long deadline;

        Prepared(String wire, boolean answer, String peer, String id, long deadline) {
            this.wire = wire;
            this.answer = answer;
            this.peer = peer;
            this.id = id;
            this.deadline = deadline;
        }
    }

    ManualConnections(SharedPreferences state, PeerTransport transport) {
        this.state = state;
        this.transport = transport;
    }

    void createOffer(String name, Consumer<Prepared> ready, Consumer<String> error)
            throws IOException, GeneralSecurityException {
        long now = System.currentTimeMillis();
        KeyPair keys = DeviceKeys.identity();
        String identity = PairingLink.newInvite(name, keys, now, DeviceKeys.messageKeys().getPublic());
        PairingLink link = PairingLink.read(identity, now);
        offer = null;
        prepared = null;
        transport.cancelInvitation(OUTGOING);
        begin(link, OUTGOING, identity, now + DirectInvite.LIFETIME, null, keys, ready, error);
    }

    void respond(DirectInvite invite, String name, Consumer<Prepared> ready, Consumer<String> error)
            throws IOException, GeneralSecurityException {
        long now = System.currentTimeMillis();
        KeyPair keys = DeviceKeys.identity();
        String peer = invite.identity.fingerprint;
        if (!invite.offer() || now >= invite.deadline
                || peer.equals(PairingLink.fingerprint(keys.getPublic()))) throw new IOException("P2P daveti geçersiz.");
        contact(invite).save(state, state.edit(), alias(invite));
        if (transport.hasInvitation(peer, invite.identity.nonce)) {
            Prepared last = prepared();
            if (last != null && last.answer && last.id.equals(invite.identity.nonce)) {
                ready.accept(last);
                return;
            }
            throw new IOException("Bu davet zaten açık. Hazır paketi paylaş veya yeni davet oluştur.");
        }
        String identity = PairingLink.respond(invite.identity, name, keys, DeviceKeys.messageKeys().getPublic());
        transport.cancelInvitation(peer);
        waiting.put(peer, invite);
        try {
            begin(invite.identity, peer, identity, invite.deadline, invite.sdp, keys, ready, error);
        } catch (IOException failure) {
            waiting.remove(peer);
            throw failure;
        }
    }

    private void begin(PairingLink link, String peer, String identity, long deadline, String remote,
                       KeyPair keys, Consumer<Prepared> ready, Consumer<String> error) throws IOException {
        boolean answer = remote != null;
        if (!transport.beginInvitation(peer, link.nonce, deadline - System.currentTimeMillis(), remote,
                new PeerTransport.Invitation() {
                    @Override public void ready(String sdp) {
                        try {
                            String wire = DirectInvite.create(identity, deadline, sdp, keys);
                            if (!answer) offer = DirectInvite.read(wire, System.currentTimeMillis());
                            prepared = new Prepared(wire, answer, peer, link.nonce, deadline);
                            ready.accept(prepared);
                        } catch (IOException | GeneralSecurityException | IllegalArgumentException invalid) {
                            transport.cancelInvitation(peer);
                            error.accept("P2P paylaşım paketi hazırlanamadı.");
                        }
                    }
                    @Override public void failed(String reason) { error.accept(reason); }
                })) throw new IOException("P2P daveti başlatılamadı. Yeni bir davet oluştur.");
    }

    void applyAnswer(DirectInvite answer) throws IOException {
        if (offer == null || !answer.answers(offer) || answer.deadline <= System.currentTimeMillis()
                || offer.identity.fingerprint.equals(answer.identity.fingerprint)) {
            throw new IOException("Bu yanıt açık bir P2P davetiyle eşleşmiyor. Yeni davet oluştur.");
        }
        String peer = answer.identity.fingerprint;
        contact(answer).save(state, state.edit(), alias(answer));
        transport.cancelInvitation(peer);
        waiting.put(peer, answer);
        try {
            if (!transport.applyInvitationAnswer(OUTGOING, offer.identity.nonce, peer, answer.sdp)) {
                throw new IOException("Bekleyen P2P daveti kapandı. Yeni davet oluştur.");
            }
        } catch (IOException failure) {
            waiting.remove(peer);
            throw failure;
        }
        offer = null;
    }

    List<String> acceptConnected() {
        List<String> connected = new ArrayList<>();
        for (DirectInvite invite : new ArrayList<>(waiting.values())) {
            String peer = invite.identity.fingerprint;
            if (!transport.hasInvitation(peer, invite.identity.nonce)) {
                waiting.remove(peer);
                continue;
            }
            if (!transport.hasOpenChannel(peer)) continue;
            waiting.remove(peer);
            try {
                SharedPreferences.Editor editor = state.edit().putBoolean(InternetRelay.P2P_ONLY_KEY, true);
                contact(invite).save(state, editor, alias(invite));
                if (!editor.commit()) throw new IOException("Cihaza kayıt yapılamadı.");
                connected.add(peer);
            } catch (IOException invalid) {
                transport.cancelInvitation(peer);
            }
        }
        return connected;
    }

    Prepared prepared() {
        return prepared != null && prepared.deadline > System.currentTimeMillis()
                && transport.hasInvitation(prepared.peer, prepared.id) ? prepared : null;
    }

    void cancelPending() {
        offer = null;
        List<String> pending = new ArrayList<>(waiting.keySet());
        waiting.clear();
        for (String peer : pending) transport.cancelInvitation(peer);
        transport.cancelPendingInvitations();
    }

    void forget(String peer) {
        waiting.remove(peer);
        transport.cancelInvitation(peer);
    }

    private String alias(DirectInvite invite) {
        return state.getString("contact." + invite.identity.fingerprint, invite.identity.name);
    }

    private static PhoneDirectory.Contact contact(DirectInvite invite) {
        PairingLink link = invite.identity;
        return new PhoneDirectory.Contact(link.fingerprint, link.name, link.signingKey, link.messageKey);
    }
}
