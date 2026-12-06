import forge from 'node-forge';
import { p256 } from '@noble/curves/p256';
import { sha256 } from '@noble/hashes/sha256';

const utf8 = new TextEncoder();
const decoder = new TextDecoder('utf-8', { fatal: true });
const invitePrefix = 'closecells://davet/';
const messagePrefix = 'closecells://mesaj/';
const magic = 'CloseCells/Invite/1\n';
export const inviteReceiptPrefix = 'CC7-INVITE-ACK:';
export const deliveryPrefix = 'CC6-ACK:';
const ecSpkiPrefix = Uint8Array.from([0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01,
    0x06, 0x08, 0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07, 0x03, 0x42, 0x00]);
export const idFormat = /^[A-Za-z0-9_-]{43}$/;
export const uuidFormat = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
export const day = 86_400_000;
export const messageLifetime = 7 * day;
const clockSkew = 300_000;
const rsa = forge.pki.rsa;

function require(value, message = 'CloseCells paketi geçersiz.') {
    if (!value) throw new Error(message);
}
const binary = bytes => Array.from(bytes, byte => String.fromCharCode(byte)).join('');
const bytes = text => Uint8Array.from(text, character => character.charCodeAt(0));
const concat = (...parts) => Uint8Array.from(parts.flatMap(part => Array.from(part)));
const b64 = data => btoa(binary(data)).replaceAll('+', '-').replaceAll('/', '_').replace(/=+$/, '');
function from64(value) {
    require(typeof value === 'string' && /^[A-Za-z0-9_-]+$/.test(value));
    const decoded = bytes(atob(value.replaceAll('-', '+').replaceAll('_', '/')));
    require(b64(decoded) === value);
    return decoded;
}
function random(length) {
    require(globalThis.crypto?.getRandomValues, 'Güvenli rastgele sayı kaynağı bulunamadı.');
    return globalThis.crypto.getRandomValues(new Uint8Array(length));
}
export function uuid() {
    const data = random(16);
    data[6] = (data[6] & 15) | 64;
    data[8] = (data[8] & 63) | 128;
    const hex = Array.from(data, byte => byte.toString(16).padStart(2, '0')).join('');
    return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`;
}

class Writer {
    content = [];
    append(data) { this.content.push(...data); }
    short(n) { this.append([n >>> 8, n & 255]); }
    time(value) {
        const data = new DataView(new ArrayBuffer(8));
        data.setBigInt64(0, BigInt(value));
        this.append(new Uint8Array(data.buffer));
    }
    block(data) { this.short(data.length); this.append(data); }
    utf(text) {
        // Java DataOutputStream uses modified UTF-8 with one encoded value per UTF-16 unit.
        const data = [];
        for (let i = 0; i < text.length; i++) {
            const n = text.charCodeAt(i);
            if (n >= 1 && n <= 0x7f) data.push(n);
            else if (n < 0x800) data.push(0xc0 | (n >> 6), 0x80 | (n & 63));
            else data.push(0xe0 | (n >> 12), 0x80 | ((n >> 6) & 63), 0x80 | (n & 63));
        }
        this.block(data);
    }
    data() { return Uint8Array.from(this.content); }
}

class Reader {
    constructor(data) { this.data = data; this.offset = 0; }
    take(size) {
        const end = this.offset + size;
        require(end <= this.data.length);
        const part = this.data.subarray(this.offset, end);
        this.offset = end;
        return part;
    }
    byte() { return this.take(1)[0]; }
    short() { return (this.byte() << 8) | this.byte(); }
    time() {
        const data = this.take(8);
        const number = Number(new DataView(data.buffer, data.byteOffset, 8).getBigInt64(0));
        require(Number.isSafeInteger(number));
        return number;
    }
    block() { return this.take(this.short()); }
    utf() {
        const data = this.block();
        let value = '';
        let i = 0;
        const continuation = () => {
            const next = data[i++];
            require(next >= 128 && next < 192);
            return next & 63;
        };
        while (i < data.length) {
            const head = data[i++];
            if (head > 0 && head < 128) value += String.fromCharCode(head);
            else if (head >= 192 && head < 224) {
                const n = ((head & 31) << 6) | continuation();
                require(n === 0 || n >= 128);
                value += String.fromCharCode(n);
            } else if (head >= 224 && head < 240) {
                const n = ((head & 15) << 12) | (continuation() << 6) | continuation();
                require(n >= 2048);
                value += String.fromCharCode(n);
            } else require(false);
        }
        return value;
    }
    done() { require(this.offset === this.data.length); }
}

export function validName(name) {
    return typeof name === 'string' && name.length <= 40 && name.trim().length > 0 && !/[\p{Cc}\p{Cf}]/u.test(name);
}
export function fingerprint(spki) { return b64(sha256(from64(spki))); }
function ecRaw(spki) {
    const data = from64(spki);
    require(data.length === ecSpkiPrefix.length + 65 && ecSpkiPrefix.every((byte, index) => data[index] === byte));
    return data.subarray(ecSpkiPrefix.length);
}
function sign(data, identity) { return b64(p256.sign(sha256(data), from64(identity.ecPrivate)).toDERRawBytes()); }
function verify(data, encodedSignature, ec) {
    const signature = p256.Signature.fromDER(from64(encodedSignature));
    return p256.verify(signature, sha256(data), ecRaw(ec), { lowS: false });
}
function publicRSA(key) {
    const encoded = from64(key);
    require(encoded.length >= 256 && encoded.length <= 512);
    const parsed = forge.pki.publicKeyFromAsn1(forge.asn1.fromDer(binary(encoded)));
    require(parsed.n.bitLength() === 2048 && parsed.e.toString(10) === '65537');
    return parsed;
}
function oaep() {
    // The Android protocol uses SHA-256 for OAEP and SHA-1 for the MGF1 mask.
    return { md: forge.md.sha256.create(), mgf1: { md: forge.md.sha1.create() } };
}
export function makeIdentity() {
    let secret;
    do { secret = random(32); } while (!p256.utils.isValidPrivateKey(secret));
    const keys = rsa.generateKeyPair({ bits: 2048, e: 65537, prng: { getBytesSync: length => binary(random(length)) } });
    const ec = b64(concat(ecSpkiPrefix, p256.getPublicKey(secret, false)));
    const rsaKey = b64(bytes(forge.asn1.toDer(forge.pki.publicKeyToAsn1(keys.publicKey)).getBytes()));
    return { id: fingerprint(ec), ec, rsa: rsaKey, ecPrivate: b64(secret), rsaPrivate: forge.pki.privateKeyToPem(keys.privateKey) };
}

function signed(prefix, payload, identity) { return `${prefix}${b64(payload)}.${sign(payload, identity)}`; }
function readSigned(frame, prefix) {
    require(typeof frame === 'string' && frame.length <= 2048 && frame.startsWith(prefix));
    const parts = frame.slice(prefix.length).split('.');
    require(parts.length === 2);
    return [from64(parts[0]), parts[1]];
}
export function makeInvite(name, identity, now = Date.now(), invitation = null) {
    require(validName(name), 'Görünen ad 1 ile 40 karakter arasında olmalı.');
    require(!invitation || (invitation.type === 1 && invitation.expiry > now));
    const writer = new Writer();
    writer.append([2, invitation ? 2 : 1]);
    writer.utf(name);
    writer.utf(invitation?.nonce ?? uuid());
    writer.utf(invitation?.id ?? '');
    writer.time(invitation?.expiry ?? now + day);
    writer.block(from64(identity.ec));
    writer.block(from64(identity.rsa));
    return signed(invitePrefix, writer.data(), identity);
}
export function readInvite(frame, now = Date.now()) {
    const [data, signature] = readSigned(frame, invitePrefix);
    const reader = new Reader(data);
    require(reader.byte() === 2, 'Mesajlaşma anahtarı içeren yeni bir davet gerekli.');
    const type = reader.byte();
    const name = reader.utf(), nonce = reader.utf(), target = reader.utf(), expiry = reader.time();
    const ec = b64(reader.block()), rsaKey = b64(reader.block());
    reader.done();
    require((type === 1 && target === '' || type === 2 && idFormat.test(target)) && validName(name) && uuidFormat.test(nonce));
    require(expiry > now && expiry <= now + day + clockSkew, 'Davetin süresi dolmuş veya cihazın saati farklı.');
    publicRSA(rsaKey);
    require(verify(data, signature, ec), 'Davet imzası doğrulanamadı.');
    return { type, name, nonce, target, expiry, ec, rsa: rsaKey, id: fingerprint(ec) };
}
export function answers(response, invitation) {
    return response.type === 2 && invitation.type === 1 && response.target === invitation.id
        && response.nonce === invitation.nonce && response.expiry === invitation.expiry;
}
const invitationBody = response => utf8.encode(`CloseCells 0.07 davet onayı:${response.nonce}:${response.target}:${response.id}:${response.expiry}`.replace('ı:', '?:'));
export function makeInviteReceipt(response, identity) {
    require(response.type === 2 && response.target === identity.id);
    return `${inviteReceiptPrefix}${response.nonce}:${sign(invitationBody(response), identity)}`;
}
export function checkInviteReceipt(frame, response, inviter) {
    const prefix = `${inviteReceiptPrefix}${response.nonce}:`;
    return frame.length <= 245 && frame.startsWith(prefix) && response.target === fingerprint(inviter.ec)
        && verify(invitationBody(response), frame.slice(prefix.length), inviter.ec);
}
export const inviteFile = frame => magic + frame;
export function readInviteFile(content) {
    require(content.length <= 4096 && content.startsWith(magic), 'Bu dosya CloseCells daveti değil.');
    return content.slice(magic.length).trim();
}

export function makeMessage(text, identity, recipient, now = Date.now()) {
    const plaintext = utf8.encode(text);
    require(text.trim().length && plaintext.length <= 160, 'Mesaj en fazla 160 bayt olabilir.');
    require(recipient.id === fingerprint(recipient.ec));
    const writer = new Writer();
    const id = uuid();
    writer.append([1]);
    writer.utf(identity.id);
    writer.utf(recipient.id);
    writer.utf(id);
    writer.time(now);
    const options = { ...oaep(), seed: binary(random(32)) };
    writer.append(bytes(publicRSA(recipient.rsa).encrypt(binary(plaintext), 'RSA-OAEP', options)));
    return { to: recipient.id, id, frame: signed(messagePrefix, writer.data(), identity), time: now };
}
export function openMessage(frame, identity, sender, time = Date.now()) {
    const [data, signature] = readSigned(frame, messagePrefix);
    const reader = new Reader(data);
    const version = reader.byte();
    if (version !== 1) return null;
    const from = reader.utf(), to = reader.utf(), id = reader.utf(), created = reader.time();
    const encrypted = reader.take(256);
    reader.done();
    require(from === sender.id && from === fingerprint(sender.ec) && to === identity.id && uuidFormat.test(id));
    require(created > time - messageLifetime && created <= time + clockSkew);
    require(verify(data, signature, sender.ec), 'Mesaj imzası doğrulanamadı.');
    const text = forge.pki.privateKeyFromPem(identity.rsaPrivate).decrypt(binary(encrypted), 'RSA-OAEP', oaep());
    require(text.length > 0 && text.length <= 160);
    return { from, to, id, time: created, text: decoder.decode(bytes(text)) };
}
const deliveryBody = (id, from, to) => utf8.encode(`CloseCells 0.06 teslim onay? ${id}:${from}:${to}`);
export function makeDelivery(message, identity) {
    require(message.to === identity.id);
    return `${deliveryPrefix}${message.id}:${sign(deliveryBody(message.id, message.from, message.to), identity)}`;
}
export function checkDelivery(frame, packet, identity, contact) {
    const prefix = `${deliveryPrefix}${packet.id}:`;
    return frame.length <= 240 && frame.startsWith(prefix) && packet.to === contact.id
        && contact.id === fingerprint(contact.ec) && verify(deliveryBody(packet.id, identity.id, packet.to), frame.slice(prefix.length), contact.ec);
}
export function relayRequest(identity, outgoing, received, now = Date.now()) {
    require(outgoing.length <= 20 && received.length <= 20);
    const body = JSON.stringify({ nonce: uuid(), time: now,
        outgoing: outgoing.map(({ to, id, frame }) => ({ to, id, frame })), received });
    return { body, key: identity.ec, signature: sign(utf8.encode(`CloseCells relay v1\n${body}`), identity) };
}
export function readSettings(origin, access) {
    require(typeof origin === 'string' && /^https:\/\//i.test(origin.trim()), 'Geçerli bir HTTPS adresi gir.');
    const parsed = new URL(origin.trim());
    require(parsed.protocol === 'https:' && parsed.hostname && !parsed.username && !parsed.password
        && !parsed.search && !parsed.hash && parsed.pathname === '/' && parsed.port !== '0', 'Geçerli bir HTTPS adresi gir.');
    require(typeof access === 'string' && /^[A-Za-z0-9_-]{24,128}$/.test(access), 'Geçerli aile erişim anahtarını gir.');
    return { origin: parsed.origin, access };
}
export function readSettingsFile(content) {
    const lines = content.replace(/^\uFEFF/, '').split(/\r?\n/).map(line => line.trim());
    require(lines[0] === 'CloseCells İnternet Ayarları' && content.length <= 4096);
    const address = lines.flatMap((line, index) => line === 'HTTPS servis adresi' ? [lines[index + 1]] : []);
    const key = lines.flatMap((line, index) => line === 'Aile erişim anahtarı' ? [lines[index + 1]] : []);
    require(address.length === 1 && key.length === 1);
    return readSettings(address[0], key[0]);
}
