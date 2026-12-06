import * as p from './protocol.mjs';

const clean = () => ({ profile: '', settings: null, people: {}, messages: {}, invitations: {}, responses: {},
    confirmed: {}, outbox: {}, receipts: {}, received: {}, seen: {} });
const copy = value => JSON.parse(JSON.stringify(value));
const index = (from, id) => `${from}:${id}`;

export class Session {
    constructor(bridge, identity, state) {
        Object.assign(this, { bridge, identity, state, writing: Promise.resolve(), syncing: false });
    }
    static async open(bridge) {
        let identity = await bridge('identity.load');
        if (!identity) {
            identity = p.makeIdentity();
            await bridge('identity.save', JSON.stringify(identity));
        } else identity = JSON.parse(identity);
        const stored = await bridge('state.load');
        return new Session(bridge, identity, stored ? JSON.parse(stored) : clean());
    }
    change(update) {
        const work = this.writing.then(async () => {
            const next = copy(this.state);
            const value = update(next);
            if (JSON.stringify(next) !== JSON.stringify(this.state)) {
                await this.bridge('state.save', JSON.stringify(next));
                this.state = next;
            }
            return value;
        });
        this.writing = work.catch(() => {});
        return work;
    }
    saveProfile(profile) {
        const name = profile.trim();
        if (!p.validName(name)) throw new Error('Geçerli bir görünen ad gir.');
        return this.change(next => { next.profile = name; });
    }
    saveSettings(settings) {
        return this.change(next => {
            if (next.settings && next.settings.origin !== settings.origin) next.received = {};
            next.settings = settings;
        });
    }
    invite() {
        return this.change(next => {
            const frame = p.makeInvite(next.profile, this.identity);
            const { nonce, expiry } = p.readInvite(frame);
            next.invitations[nonce] = { frame, expiry };
            prune(next.invitations, entry => entry.expiry <= Date.now());
            return p.inviteFile(frame);
        });
    }
    inspectFile(content) {
        if (content.replace(/^\uFEFF/, '').startsWith('CloseCells İnternet Ayarları')) {
            return { kind: 'settings', ...p.readSettingsFile(content) };
        }
        const frame = p.readInviteFile(content);
        if (frame.startsWith(p.inviteReceiptPrefix)) return { kind: 'confirmation', frame };
        const invite = p.readInvite(frame);
        if (invite.id === this.identity.id) throw new Error('Bu dosyayı diğer telefonda aç.');
        return { kind: invite.type === 1 ? 'invite' : 'response', frame, invite };
    }
    accept(file) {
        return this.change(next => {
            const invitation = p.readInvite(file.frame);
            const response = p.makeInvite(next.profile, this.identity, Date.now(), invitation);
            next.responses[invitation.nonce] = { invite: file.frame, response, expiry: invitation.expiry };
            prune(next.responses, entry => entry.expiry <= Date.now());
            return p.inviteFile(response);
        });
    }
    confirm(file) {
        return this.change(next => {
            const response = p.readInvite(file.frame);
            const prior = next.confirmed[response.nonce];
            const invitation = next.invitations[response.nonce];
            if (prior?.id !== response.id || prior?.expiry !== response.expiry) {
                if (!invitation || !p.answers(response, p.readInvite(invitation.frame))) {
                    throw new Error('Bu kabul dosyası açık bir davetle eşleşmedi.');
                }
                this.add(next, response);
                next.confirmed[response.nonce] = { id: response.id, expiry: response.expiry };
                delete next.invitations[response.nonce];
                prune(next.confirmed, entry => entry.expiry <= Date.now());
            }
            return p.inviteFile(p.makeInviteReceipt(response, this.identity));
        });
    }
    pair(file) {
        return this.change(next => {
            const nonce = file.frame.split(':')[1];
            const waiting = p.uuidFormat.test(nonce) && next.responses[nonce];
            if (!waiting) throw new Error('Bu onay dosyası bekleyen bir kabul ile eşleşmedi.');
            const inviter = p.readInvite(waiting.invite);
            const response = p.readInvite(waiting.response);
            if (!p.answers(response, inviter) || !p.checkInviteReceipt(file.frame, response, inviter)) {
                throw new Error('Davet onayı doğrulanamadı.');
            }
            this.add(next, inviter);
            delete next.responses[nonce];
            return inviter.id;
        });
    }
    add(next, { id, name, ec, rsa }) {
        const previous = next.people[id];
        if (previous && (previous.ec !== ec || previous.rsa !== rsa)) throw new Error('Kişinin kayıtlı anahtarı farklı.');
        next.people[id] = { id, name, ec, rsa };
    }
    send(peer, text) {
        return this.change(next => {
            if (!next.settings) throw new Error('Önce HTTPS aktarıcısını kaydet.');
            if (!next.people[peer]) throw new Error('Önce kişiyle eşleş.');
            if (Object.keys(next.outbox).length >= 50) throw new Error('Gönderim kuyruğu dolu.');
            const packet = p.makeMessage(text.trim(), this.identity, next.people[peer]);
            next.outbox[packet.id] = packet;
            append(next, peer, { id: packet.id, time: packet.time, text: text.trim(), outgoing: true, delivered: false });
        });
    }
    async sync() {
        await this.writing;
        const settings = this.state.settings;
        if (!settings || this.syncing) return false;
        this.syncing = true;
        const now = Date.now();
        try {
            await this.change(next => {
                const expired = entry => entry.time <= now - p.messageLifetime;
                prune(next.receipts, expired);
                prune(next.outbox, expired);
                prune(next.seen, value => value <= now - p.messageLifetime);
            });
            if (this.state.settings.origin !== settings.origin || this.state.settings.access !== settings.access) return false;
            const sentReceipts = Object.values(this.state.receipts).slice(0, 12);
            const sentMessages = Object.values(this.state.outbox)
                .sort((a, b) => (a.lastSent ?? 0) - (b.lastSent ?? 0)).slice(0, 20 - sentReceipts.length);
            const received = Object.values(this.state.received).slice(0, 20);
            const request = p.relayRequest(this.identity, [...sentReceipts, ...sentMessages], received);
            const result = await this.bridge('sync', { ...settings, ...request });
            if (!result || !Array.isArray(result.accepted) || !Array.isArray(result.inbox)
                || result.accepted.length > 20 || result.inbox.length > 20) throw new Error('Aktarıcı yanıtı geçersiz.');
            if (this.state.settings.origin !== settings.origin || this.state.settings.access !== settings.access) return false;
            await this.change(next => {
                if (next.settings.origin !== settings.origin || next.settings.access !== settings.access) return;
                for (const item of received) delete next.received[index(item.from, item.id)];
                for (const item of result.accepted) {
                    const key = index(item.to, item.id);
                    const sent = sentReceipts.find(receipt => receipt.id === item.id && receipt.to === item.to);
                    if (sent && next.receipts[key]?.frame === sent.frame) delete next.receipts[key];
                }
                for (const sent of sentMessages) {
                    if (next.outbox[sent.id]) next.outbox[sent.id].lastSent = now;
                }
                for (const item of result.inbox) this.receive(next, item);
            });
            return true;
        } finally { this.syncing = false; }
    }
    receive(next, item) {
        if (!item || !p.idFormat.test(item.from) || !p.uuidFormat.test(item.id)
            || typeof item.frame !== 'string' || item.frame.length > 1200) return;
        const key = index(item.from, item.id);
        const peer = next.people[item.from];
        try {
            if (peer && item.frame.startsWith(p.deliveryPrefix)) {
                const packet = next.outbox[item.id];
                if (packet && p.checkDelivery(item.frame, packet, this.identity, peer)) {
                    delete next.outbox[item.id];
                    const row = next.messages[item.from]?.find(row => row.id === item.id && row.outgoing);
                    if (row) row.delivered = true;
                }
            } else if (peer) {
                const message = p.openMessage(item.frame, this.identity, peer);
                if (message && message.id === item.id) {
                    const frame = p.makeDelivery(message, this.identity);
                    if (!Object.prototype.hasOwnProperty.call(next.seen, key)) {
                        append(next, peer.id, { ...message, outgoing: false });
                        next.seen[key] = message.time;
                    }
                    next.receipts[key] = { to: item.from, id: item.id, frame, time: message.time };
                }
            }
        } catch {
            // Malformed or expired frames are removed from the relay without a signed delivery receipt.
        }
        next.received[key] = { from: item.from, id: item.id };
    }
}
function append(state, peer, row) {
    state.messages[peer] = [...(state.messages[peer] ?? []).slice(-199), row];
}
function prune(entries, check) {
    for (const [key, value] of Object.entries(entries)) if (check(value)) delete entries[key];
}
