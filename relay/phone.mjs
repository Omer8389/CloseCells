const E164 = /^\+[1-9][0-9]{6,14}$/;
const UUID = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const CODE = /^[0-9]{6}$/;
const SECRET = /^[A-Za-z0-9_-]{43,128}$/;
const CODE_SECONDS = 300;
const HOUR = 3_600_000;
const DAY = 24 * HOUR;
const encoder = new TextEncoder();

function result(data, status = 200) {
  return {data, status};
}

function reject(error, status) {
  return result({error}, status);
}

export function directoryEnabled(env) {
  return !!env.DB && typeof env.PHONE_DIRECTORY_KEY === "string" && SECRET.test(env.PHONE_DIRECTORY_KEY);
}

function gatewayEnabled(env) {
  return typeof env.TELEGRAM_GATEWAY_TOKEN === "string" && env.TELEGRAM_GATEWAY_TOKEN.length > 0;
}

function validName(name) {
  return typeof name === "string" && name.length > 0 && name.length <= 40
    && name.trim() === name && !/[\p{C}\r\n]/u.test(name);
}

function directoryKey(secret) {
  return crypto.subtle.importKey("raw", encoder.encode(secret), {name:"HMAC", hash:"SHA-256"}, false, ["sign"]);
}

async function numberKey(key, number) {
  const hmac = await crypto.subtle.sign("HMAC", key, encoder.encode("CloseCells phone v1\n" + number));
  return Array.from(new Uint8Array(hmac), x => x.toString(16).padStart(2, "0")).join("");
}

async function validEncryptionKey(value) {
  if (typeof value !== "string" || !/^[A-Za-z0-9_-]{360,420}$/.test(value)) return false;
  try {
    const bytes = Uint8Array.from(atob(value.replaceAll("-", "+").replaceAll("_", "/")), c => c.charCodeAt(0));
    const key = await crypto.subtle.importKey("spki", bytes,
      {name:"RSA-OAEP", hash:"SHA-256"}, false, ["encrypt"]);
    return key.algorithm.modulusLength === 2048
      && key.algorithm.publicExponent.join(",") === "1,0,1";
  } catch {
    return false;
  }
}

async function gateway(env, method, payload) {
  const fetchGateway = typeof env.PHONE_GATEWAY_FETCH === "function" ? env.PHONE_GATEWAY_FETCH : fetch;
  const response = await fetchGateway("https://gatewayapi.telegram.org/" + method, {
    method:"POST", redirect:"error", signal:AbortSignal.timeout(7_000),
    headers:{
      "Authorization":"Bearer " + env.TELEGRAM_GATEWAY_TOKEN,
      "Content-Type":"application/json"
    },
    body:JSON.stringify(payload)
  });
  if (response.status === 429 || response.status >= 500) throw new Error("gateway unavailable");
  const reply = await response.json();
  return response.ok && reply.ok === true ? reply.result : null;
}

async function limit(db, scope, now, window, max) {
  const bucket = scope + ":" + Math.floor(now / window);
  const expires = Math.floor(now / window + 1) * window;
  const row = await db.prepare(
    "INSERT INTO phone_limits (bucket,count,expires) VALUES (?,1,?) " +
    "ON CONFLICT(bucket) DO UPDATE SET count = count + 1 WHERE count < ?"
  ).bind(bucket, expires, max).run();
  return row.meta.changes === 1;
}

function identityCard(row) {
  return {
    id:row.device, name:row.display_name,
    signing:row.signing_key, encryption:row.encryption_key
  };
}

async function start(env, auth, data, now) {
  const {number, encryption, name, consent} = data;
  if (!E164.test(typeof number === "string" ? number : "") || consent !== true
      || !validName(name) || !await validEncryptionKey(encryption)) return reject("invalid_phone_request", 400);
  if (!gatewayEnabled(env)) return reject("telegram_unconfigured", 503);
  const db = env.DB;
  const key = await numberKey(await directoryKey(env.PHONE_DIRECTORY_KEY), number);
  await db.batch([
    db.prepare("DELETE FROM phone_challenges WHERE expires <= ?").bind(now),
    db.prepare("DELETE FROM phone_limits WHERE expires <= ?").bind(now)
  ]);
  if (!await limit(db, "start:device:" + auth.id, now, HOUR, 4)
      || !await limit(db, "start:number:" + key, now, HOUR, 3)
      || !await limit(db, "start:family", now, DAY, 30)) return reject("phone_rate_limited", 429);
  const sent = await gateway(env, "sendVerificationMessage", {
    phone_number:number, code_length:6, ttl:CODE_SECONDS
  });
  if (!sent || typeof sent.request_id !== "string" || sent.request_id.length === 0
      || sent.request_id.length > 128 || sent.phone_number !== number) return reject("telegram_code_unavailable", 422);
  const id = crypto.randomUUID();
  const expires = now + CODE_SECONDS * 1000;
  await db.prepare(
    "INSERT OR REPLACE INTO phone_challenges (id,device,number_key,telegram_request,encryption_key,display_name,expires) " +
    "VALUES (?,?,?,?,?,?,?)"
  ).bind(id, auth.id, key, sent.request_id, encryption, name, expires).run();
  return result({challenge:id, expires});
}

async function check(env, auth, data, now) {
  const {challenge, code, discoverable} = data;
  if (!UUID.test(typeof challenge === "string" ? challenge : "") || !CODE.test(typeof code === "string" ? code : "")
      || typeof discoverable !== "boolean") return reject("invalid_phone_request", 400);
  if (!gatewayEnabled(env)) return reject("telegram_unconfigured", 503);
  const db = env.DB;
  const row = await db.prepare(
    "UPDATE phone_challenges SET attempts = attempts + 1 " +
    "WHERE id = ? AND device = ? AND expires > ? AND attempts < 5 " +
    "RETURNING number_key,telegram_request,encryption_key,display_name"
  ).bind(challenge, auth.id, now).first();
  if (!row) return reject("challenge_unavailable", 410);
  const checked = await gateway(env, "checkVerificationStatus", {request_id:row.telegram_request, code});
  const status = checked?.verification_status?.status;
  if (status === "expired" || status === "code_max_attempts_exceeded") return reject("challenge_unavailable", 410);
  if (checked?.request_id !== row.telegram_request || status !== "code_valid") return reject("invalid_code", 422);

  const saved = await db.batch([
    db.prepare(
      "INSERT OR REPLACE INTO phone_directory (device,number_key,signing_key,encryption_key,display_name,discoverable) " +
      "SELECT device,number_key,?,encryption_key,display_name,? FROM phone_challenges " +
      "WHERE id = ? AND device = ? AND expires > ?"
    ).bind(auth.signing, discoverable ? 1 : 0, challenge, auth.id, Date.now()),
    db.prepare("DELETE FROM phone_challenges WHERE id = ? AND device = ?").bind(challenge, auth.id)
  ]);
  return saved[0].meta.changes === 1 ? result({registered:true, discoverable})
    : reject("challenge_unavailable", 410);
}

async function lookup(env, auth, data, now) {
  const many = data.action === "contacts";
  const values = many ? data.numbers : [data.number];
  if (!Array.isArray(values) || values.length < 1 || values.length > 60
      || !values.every(number => typeof number === "string" && E164.test(number))) {
    return reject("invalid_phone_request", 400);
  }
  const db = env.DB;
  const own = await db.prepare("SELECT number_key FROM phone_directory WHERE device = ?").bind(auth.id).first();
  if (!own) return reject("phone_registration_required", 403);
  if (!await limit(db, (many ? "contacts:" : "lookup:") + auth.id, now, HOUR, many ? 120 : 30)) {
    return reject("phone_rate_limited", 429);
  }
  const numbersByKey = new Map();
  const hashKey = await directoryKey(env.PHONE_DIRECTORY_KEY);
  const hashed = await Promise.all([...new Set(values)].map(async number => [number, await numberKey(hashKey, number)]));
  for (const [number, key] of hashed) {
    if (key === own.number_key) {
      if (!many) return reject("own_number", 400);
    } else {
      numbersByKey.set(key, number);
    }
  }
  if (numbersByKey.size === 0) return result({contacts:[]});
  const keys = [...numbersByKey.keys()];
  const other = await db.prepare(
    "SELECT device,number_key,signing_key,encryption_key,display_name FROM phone_directory " +
    "WHERE discoverable = 1 AND number_key IN (" + keys.map(() => "?").join(",") + ")"
  ).bind(...keys).all();
  if (other.results.length > 0) {
    await db.batch(other.results.map(row => db.prepare(
      "INSERT OR REPLACE INTO phone_links (sender,recipient,sender_number,recipient_number) VALUES (?,?,?,?)"
    ).bind(auth.id, row.device, own.number_key, row.number_key)));
  }
  if (many) return result({
    contacts:other.results.map(row => ({number:numbersByKey.get(row.number_key), contact:identityCard(row)}))
  });
  return other.results.length > 0 ? result({contact:identityCard(other.results[0])}) : reject("phone_not_found", 404);
}

export async function hasPhoneIdentity(env, device) {
  return directoryEnabled(env) && !!await env.DB.prepare("SELECT 1 FROM phone_directory WHERE device = ?")
    .bind(device).first();
}

export async function restrictPhoneOutbox(env, sender, outgoing) {
  if (outgoing.length === 0) return outgoing;
  const recipients = [...new Set(outgoing.map(packet => packet.to))];
  const placeholders = recipients.map(() => "?").join(",");
  const rows = await env.DB.prepare(
    "SELECT CASE WHEN l.sender = ? THEN l.recipient ELSE l.sender END AS peer FROM phone_links l " +
    "JOIN phone_directory s ON s.device = l.sender AND s.number_key = l.sender_number " +
    "JOIN phone_directory r ON r.device = l.recipient AND r.number_key = l.recipient_number " +
    "WHERE (l.sender = ? AND l.recipient IN (" + placeholders + ")) " +
    "OR (l.recipient = ? AND l.sender IN (" + placeholders + "))"
  ).bind(sender, sender, ...recipients, sender, ...recipients).all();
  const peers = new Set(rows.results.map(row => row.peer));
  return outgoing.filter(packet => peers.has(packet.to));
}

export async function phoneRequest(env, auth, data, now) {
  if (!directoryEnabled(env)) return reject("phone_directory_unconfigured", 503);
  switch (data.action) {
    case "start": return start(env, auth, data, now);
    case "verify": return check(env, auth, data, now);
    case "lookup":
    case "contacts": return lookup(env, auth, data, now);
    case "status": {
      const row = await env.DB.prepare("SELECT discoverable FROM phone_directory WHERE device = ?")
        .bind(auth.id).first();
      return result({registered:!!row, discoverable:row?.discoverable === 1});
    }
    case "visibility": {
      if (typeof data.discoverable !== "boolean") return reject("invalid_phone_request", 400);
      const changed = await env.DB.prepare("UPDATE phone_directory SET discoverable = ? WHERE device = ?")
        .bind(data.discoverable ? 1 : 0, auth.id).run();
      return changed.meta.changes === 1 ? result({registered:true, discoverable:data.discoverable})
        : reject("phone_registration_required", 403);
    }
    default: return reject("invalid_phone_request", 400);
  }
}

export async function addPhoneCards(env, recipient, messages) {
  if (!directoryEnabled(env) || messages.length === 0) return messages;
  const senders = [...new Set(messages.map(message => message.from))];
  const permitted = await env.DB.prepare(
    "SELECT p.device,p.signing_key,p.encryption_key,p.display_name FROM phone_links l " +
    "JOIN phone_directory p ON p.device = l.sender AND p.number_key = l.sender_number " +
    "JOIN phone_directory r ON r.device = l.recipient AND r.number_key = l.recipient_number " +
    "WHERE l.recipient = ? AND r.discoverable = 1 AND l.sender IN (" +
    senders.map(() => "?").join(",") + ")"
  ).bind(recipient, ...senders).all();
  const cards = new Map(permitted.results.map(row => [row.device, identityCard(row)]));
  return messages.map(message => cards.has(message.from)
    ? {...message, phoneContact:cards.get(message.from)} : message);
}
