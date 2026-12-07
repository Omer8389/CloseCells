import {addPhoneCards, directoryEnabled, hasPhoneIdentity, phoneRequest, restrictPhoneOutbox} from "./phone.mjs";

const API = "/v1/sync";
const PHONE_API = "/v1/phone";
const WINDOW = 120_000;
const TTL = 86_400_000;
const MAX_ITEMS = 20;
const LIMIT = 120;
const ID = /^[A-Za-z0-9_-]{43}$/;
const MESSAGE = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const encoder = new TextEncoder();

function encode(bytes) {
  return btoa(String.fromCharCode(...bytes)).replace(/=+$/, "").replaceAll("+", "-").replaceAll("/", "_");
}

function decode(value) {
  if (!/^[A-Za-z0-9_-]+$/.test(value)) throw new Error("encoding");
  return Uint8Array.from(atob(value.replaceAll("-", "+").replaceAll("_", "/")), c => c.charCodeAt(0));
}

function rawSignature(der) {
  if (der.length < 8 || der.length > 72 || der[0] !== 48 || der[1] !== der.length - 2)
    throw new Error("signature");
  const raw = new Uint8Array(64);
  let offset = 2;
  for (let half = 0; half < 2; half++) {
    if (der[offset++] !== 2) throw new Error("signature");
    let length = der[offset++];
    const end = offset + length;
    if (length < 1 || length > 33 || end > der.length || der[offset] >= 128)
      throw new Error("signature");
    if (length > 1 && der[offset] === 0) { offset++; length--; }
    if (length > 32) throw new Error("signature");
    raw.set(der.subarray(offset, end), half * 32 + 32 - length);
    offset = end;
  }
  if (offset !== der.length) throw new Error("signature");
  return raw;
}

async function authenticate(request, body, domain) {
  const encoded = request.headers.get("x-closecells-key") ?? "";
  const signature = request.headers.get("x-closecells-signature") ?? "";
  if (encoded.length > 160 || signature.length > 100) throw new Error("credentials");
  const der = decode(encoded);
  const key = await crypto.subtle.importKey("spki", der, {name:"ECDSA",namedCurve:"P-256"}, false, ["verify"]);
  if (!await crypto.subtle.verify({name:"ECDSA",hash:"SHA-256"}, key,
      rawSignature(decode(signature)), encoder.encode(domain + "\n" + body))) {
    throw new Error("credentials");
  }
  return encode(new Uint8Array(await crypto.subtle.digest("SHA-256", der)));
}

function sameSecret(a, b) {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return diff === 0;
}

function valid(packet) {
  return packet && typeof packet.to === "string" && ID.test(packet.to)
    && typeof packet.id === "string" && MESSAGE.test(packet.id)
    && typeof packet.frame === "string" && packet.frame.length <= 1200
    && (/^closecells:\/\/mesaj\/[A-Za-z0-9_.-]+$/.test(packet.frame)
        || packet.frame.startsWith("CC6-ACK:" + packet.id + ":")
           && /^[A-Za-z0-9_:-]+$/.test(packet.frame));
}

function reply(data, status = 200) {
  return Response.json(data, {status, headers:{"Cache-Control":"no-store","X-Content-Type-Options":"nosniff"}});
}

async function boundedBody(request) {
  if (!request.body) throw new Error("missing");
  const read = request.body.getReader();
  const decoder = new TextDecoder("utf-8", {fatal:true});
  let length = 0;
  let text = "";
  try {
    for (;;) {
      const part = await read.read();
      if (part.done) return text + decoder.decode();
      length += part.value.byteLength;
      if (length > 32_768) { await read.cancel(); throw new Error("size"); }
      text += decoder.decode(part.value, {stream:true});
    }
  } finally {
    read.releaseLock();
  }
}

export default {
  async fetch(request, env) {
    const route = new URL(request.url).pathname;
    if (request.method === "GET" && route === "/health") return reply({ok:true});
    if (request.method !== "POST" || (route !== API && route !== PHONE_API))
      return reply({error:"not_found"}, 404);
    const phone = route === PHONE_API;
    const token = request.headers.get("authorization") ?? "";
    if (typeof env.RELAY_ACCESS_KEY !== "string" || env.RELAY_ACCESS_KEY.length < 24)
      return reply({error:"unconfigured"}, 503);
    const familyAccess = sameSecret(token, "Bearer " + env.RELAY_ACCESS_KEY);
    if (!familyAccess && (token !== "" || !directoryEnabled(env))) return reply({error:"unauthorized"}, 401);

    let body, input, sender;
    try {
      body = await boundedBody(request);
      input = JSON.parse(body);
      sender = await authenticate(request, body, phone ? "CloseCells phone v1" : "CloseCells relay v1");
    } catch {
      return reply({error:"invalid_request"}, 400);
    }
    const now = Date.now();
    const {time, nonce, outgoing, received} = input ?? {};
    if (!Number.isSafeInteger(time) || Math.abs(now - time) > WINDOW || typeof nonce !== "string"
        || !MESSAGE.test(nonce)) return reply({error:"invalid_request"}, 400);
    if (!phone && (!Array.isArray(outgoing) || outgoing.length > MAX_ITEMS
        || !Array.isArray(received) || received.length > MAX_ITEMS
        || !outgoing.every(x => valid(x) && x.to !== sender)
        || !received.every(x => x && typeof x.from === "string" && ID.test(x.from)
          && typeof x.id === "string" && MESSAGE.test(x.id)))) return reply({error:"invalid_packet"}, 400);

    const db = env.DB;
    try {
      if (!familyAccess && !phone && !await hasPhoneIdentity(env, sender))
        return reply({error:"phone_registration_required"}, 403);
      const replay = await db.prepare("INSERT OR IGNORE INTO used_nonce(device, nonce, expiry) VALUES (?, ?, ?)")
        .bind(sender, nonce, now + 2 * WINDOW).run();
      if (replay.meta.changes !== 1) return reply({error:"duplicate_request"}, 409);
      if (phone) {
        await db.prepare("DELETE FROM used_nonce WHERE expiry <= ?").bind(now).run();
        const outcome = await phoneRequest(env, {id:sender, signing:request.headers.get("x-closecells-key")}, input, now);
        return reply(outcome.data, outcome.status);
      }
      const allowed = familyAccess ? outgoing : await restrictPhoneOutbox(env, sender, outgoing);
      const operations = [
        db.prepare("DELETE FROM used_nonce WHERE expiry <= ?").bind(now),
        db.prepare("DELETE FROM mailbox WHERE expiry <= ?").bind(now)
      ];
      for (const item of received) {
        operations.push(db.prepare("DELETE FROM mailbox WHERE recipient = ? AND sender = ? AND id = ?")
          .bind(sender, item.from, item.id));
      }
      for (const item of allowed) {
        operations.push(db.prepare(
          "INSERT OR IGNORE INTO mailbox (recipient, sender, id, frame, expiry) " +
          "SELECT ?, ?, ?, ?, ? WHERE " +
          "(SELECT count(*) FROM mailbox WHERE recipient = ?) < ? AND " +
          "(SELECT count(*) FROM mailbox WHERE sender = ?) < ?"
        ).bind(item.to, sender, item.id, item.frame, now + TTL, item.to, LIMIT, sender, LIMIT));
      }
      const results = await db.batch(operations);
      const accepted = [];
      for (const [index, item] of allowed.entries()) {
        const result = results[2 + received.length + index];
        if (result.meta.changes || await db.prepare(
          "SELECT 1 AS present FROM mailbox WHERE recipient = ? AND sender = ? AND id = ? AND frame = ?"
        ).bind(item.to, sender, item.id, item.frame).first()) {
          accepted.push({to:item.to,id:item.id});
        }
      }
      const inbox = await db.prepare(
        "SELECT sender AS 'from', id, frame FROM mailbox WHERE recipient = ? AND expiry > ? ORDER BY expiry, rowid LIMIT 20"
      ).bind(sender, now).all();
      const messages = input.phoneDirectory === true
        ? await addPhoneCards(env, sender, inbox.results) : inbox.results;
      return reply({inbox:messages, accepted});
    } catch {
      return reply({error:"temporary_failure"}, 503);
    }
  }
};
