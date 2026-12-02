import assert from "node:assert/strict";
import {createHash, createSign, generateKeyPairSync, randomUUID} from "node:crypto";
import {test} from "node:test";
import worker from "./worker.mjs";
import {createDatabase} from "./serve.mjs";

const token = "test-only-access-key-48-characters-abcdef";
function identity() {
  const {publicKey, privateKey} = generateKeyPairSync("ec", {namedCurve:"P-256"});
  const spki = publicKey.export({type:"spki",format:"der"});
  return {
    key:spki.toString("base64url"), privateKey,
    id:createHash("sha256").update(spki).digest("base64url")
  };
}
function request(person, outgoing = [], received = [], access = token, nonce = randomUUID(), phoneDirectory = false) {
  return signedRequest(person, "/v1/sync", {outgoing,received,phoneDirectory}, access, nonce);
}
function signedRequest(person, path, fields, access = token, nonce = randomUUID()) {
  const body = JSON.stringify({time:Date.now(),nonce,...fields});
  const domain = path === "/v1/phone" ? "CloseCells phone v1" : "CloseCells relay v1";
  const signature = createSign("sha256").update(domain + "\n" + body)
    .sign(person.privateKey).toString("base64url");
  return new Request("https://relay.example" + path, {
    method:"POST", body, headers:{...(access ? {"Authorization":"Bearer " + access} : {}),
      "X-CloseCells-Key":person.key,"X-CloseCells-Signature":signature}
  });
}

test("two devices exchange packets over separate requests and delete after receipt", async () => {
  const db = createDatabase();
  try {
    const env = {DB:db,RELAY_ACCESS_KEY:token};
    const alice = identity(), bob = identity(), other = identity();
    const message = randomUUID();
    const frame = "closecells://mesaj/QUJD.REVG";
    const sent = await worker.fetch(request(alice,[{to:bob.id,id:message,frame}]),env);
    assert.equal(sent.status,200);
    assert.equal((await sent.json()).accepted.length,1);
    assert.deepEqual((await (await worker.fetch(request(other),env)).json()).inbox,[]);
    const receive = await worker.fetch(request(bob),env);
    assert.deepEqual((await receive.json()).inbox,[{from:alice.id,id:message,frame}]);
    const ack = "CC6-ACK:" + message + ":QUJD";
    const mark = await worker.fetch(request(bob,[{to:alice.id,id:message,frame:ack}],
      [{from:alice.id,id:message}]),env);
    assert.deepEqual((await mark.json()).inbox,[]);
    assert.deepEqual((await (await worker.fetch(request(alice),env)).json()).inbox,
      [{from:bob.id,id:message,frame:ack}]);
  } finally { db.close(); }
});

test("wrong access key, wrong signing key and replay are rejected", async () => {
  const db = createDatabase();
  try {
    const env = {DB:db,RELAY_ACCESS_KEY:token};
    const a = identity(), b = identity(), nonce = randomUUID();
    assert.equal((await worker.fetch(request(a,[],[],"wrong"),env)).status,401);
    assert.equal((await worker.fetch(request({...a,key:b.key}),env)).status,400);
    assert.equal((await worker.fetch(request(a,[],[],token,nonce),env)).status,200);
    assert.equal((await worker.fetch(request(a,[],[],token,nonce),env)).status,409);
  } finally { db.close(); }
});

test("HTTPS mailbox carries ordered attachment chunks and deletes consumed entries", async () => {
  const db = createDatabase();
  try {
    const env = {DB:db,RELAY_ACCESS_KEY:token};
    const sender = identity(), recipient = identity();
    const outgoing = Array.from({length:12}, (_, i) => ({
      to:recipient.id,
      id:randomUUID(),
      frame:"closecells://mesaj/a18." + Buffer.alloc(837, i).toString("base64url")
    }));
    const sent = await worker.fetch(request(sender,outgoing),env);
    assert.equal(sent.status,200);
    assert.equal((await sent.json()).accepted.length,outgoing.length);
    const seen = await (await worker.fetch(request(recipient),env)).json();
    assert.deepEqual(seen.inbox,outgoing.map(({id,frame}) => ({from:sender.id,id,frame})));
    const receipts = seen.inbox.map(({from,id}) => ({from,id}));
    assert.deepEqual((await (await worker.fetch(request(recipient,[],receipts),env)).json()).inbox,[]);
  } finally { db.close(); }
});

const aliceNumber = "+905550001101";
const bobNumber = "+447700900112";

function phoneFixture(t) {
  const db = createDatabase();
  t.after(() => db.close());
  const env = {
    DB:db, RELAY_ACCESS_KEY:token, PHONE_DIRECTORY_KEY:"test-directory-secret-that-is-at-least-43-characters",
    TELEGRAM_GATEWAY_TOKEN:"test-only-telegram-token"
  };
  const sent = new Map();
  env.PHONE_GATEWAY_FETCH = async (address, options) => {
    assert.equal(new URL(address).origin, "https://gatewayapi.telegram.org");
    assert.equal(options.headers.Authorization, "Bearer test-only-telegram-token");
    const payload = JSON.parse(options.body);
    if (new URL(address).pathname === "/sendVerificationMessage") {
      assert.equal(payload.ttl, 300);
      assert.equal(payload.code_length, 6);
      const requestId = randomUUID();
      sent.set(requestId, payload.phone_number);
      return Response.json({ok:true,result:{request_id:requestId,phone_number:payload.phone_number}});
    }
    assert.equal(new URL(address).pathname, "/checkVerificationStatus");
    assert.ok(sent.has(payload.request_id));
    return Response.json({ok:true,result:{
      request_id:payload.request_id,
      verification_status:{status:payload.code === "123456" ? "code_valid" : "code_invalid"}
    }});
  };
  return {env,sent};
}

function numberRequest(env, person, action, fields = {}, nonce = randomUUID(), access = token) {
  return worker.fetch(signedRequest(person, "/v1/phone", {action,...fields}, access, nonce), env);
}

async function startCode(env, person, number, name, access = token) {
  const {publicKey} = generateKeyPairSync("rsa", {modulusLength:2048});
  const encryption = publicKey.export({type:"spki",format:"der"}).toString("base64url");
  const started = await numberRequest(env, person, "start", {number, name, encryption, consent:true}, randomUUID(), access);
  assert.equal(started.status,200);
  return {challenge:(await started.json()).challenge,encryption};
}

async function verifyCode(env, person, challenge, discoverable, code = "123456", access = token) {
  return numberRequest(env, person, "verify", {challenge,discoverable,code}, randomUUID(), access);
}

test("Telegram verification binds a phone number to the requesting signing key and detects wrong codes", async t => {
  const {env,sent} = phoneFixture(t);
  const a = identity(), b = identity();
  const {challenge} = await startCode(env,a,aliceNumber,"Ömer");
  assert.equal(sent.size,1);
  assert.equal((await verifyCode(env,b,challenge,true)).status,410);
  assert.equal((await verifyCode(env,a,challenge,true,"654321")).status,422);
  assert.equal((await numberRequest(env,a,"lookup",{number:bobNumber})).status,403);
  assert.deepEqual(await (await verifyCode(env,a,challenge,true)).json(),{registered:true,discoverable:true});
  assert.equal((await verifyCode(env,a,challenge,true)).status,410);
  const entries = env.DB.prepare("SELECT * FROM phone_directory").bind().all().results;
  assert.equal(entries.length,1);
  assert.equal(entries[0].device,a.id);
  assert.equal(entries[0].signing_key,a.key);
  assert.ok(!JSON.stringify(entries).includes(aliceNumber));
});

test("verified lookup authorizes the first encrypted mailbox packet for the exact discoverable device", async t => {
  const {env} = phoneFixture(t);
  const a = identity(), b = identity(), outsider = identity();
  const ac = await startCode(env,a,aliceNumber,"Ömer");
  const bc = await startCode(env,b,bobNumber,"Fatma");
  assert.equal((await verifyCode(env,a,ac.challenge,false)).status,200);
  assert.equal((await verifyCode(env,b,bc.challenge,true)).status,200);
  assert.equal((await numberRequest(env,outsider,"lookup",{number:bobNumber})).status,403);
  assert.equal((await numberRequest(env,b,"lookup",{number:aliceNumber})).status,404);

  const card = await (await numberRequest(env,a,"lookup",{number:bobNumber})).json();
  assert.deepEqual(card.contact,{id:b.id,name:"Fatma",signing:b.key,encryption:bc.encryption});
  const frame = "closecells://mesaj/QUJD.REVG";
  const first = {id:randomUUID(),to:b.id,frame};
  const other = {id:randomUUID(),to:b.id,frame};
  await worker.fetch(request(a,[first]),env);
  await worker.fetch(request(outsider,[other]),env);

  const legacy = await (await worker.fetch(request(b),env)).json();
  assert.equal(legacy.inbox.length,2);
  assert.ok(legacy.inbox.every(message => message.phoneContact === undefined));
  const inbox = await (await worker.fetch(request(b,[],[],token,randomUUID(),true),env)).json();
  assert.deepEqual(inbox.inbox.find(message => message.id === first.id).phoneContact,
    {id:a.id,name:"Ömer",signing:a.key,encryption:ac.encryption});
  assert.equal(inbox.inbox.find(message => message.id === other.id).phoneContact,undefined);

  assert.equal((await numberRequest(env,b,"visibility",{discoverable:false})).status,200);
  assert.equal((await numberRequest(env,a,"lookup",{number:bobNumber})).status,404);
  const hidden = await (await worker.fetch(request(b,[],[],token,randomUUID(),true),env)).json();
  assert.ok(hidden.inbox.every(message => message.phoneContact === undefined));
});

test("Telegram codes require consent, respect send limits, and cannot replay a signed start request", async t => {
  const {env,sent} = phoneFixture(t);
  const a = identity();
  const {publicKey} = generateKeyPairSync("rsa", {modulusLength:2048});
  const encryption = publicKey.export({type:"spki",format:"der"}).toString("base64url");
  const fields = {number:aliceNumber,name:"Ömer",encryption,consent:true};
  assert.equal((await numberRequest(env,a,"start",{...fields,consent:false})).status,400);
  assert.equal((await numberRequest(env,a,"start",{...fields,number:"05550001101"})).status,400);
  const nonce = randomUUID();
  const committed = signedRequest(a,"/v1/phone",{action:"start",...fields},token,nonce);
  const replay = committed.clone();
  assert.equal((await worker.fetch(committed,env)).status,200);
  assert.equal((await worker.fetch(replay,env)).status,409);
  for (let i = 0; i < 2; ++i) assert.equal((await numberRequest(env,a,"start",fields)).status,200);
  assert.equal((await numberRequest(env,a,"start",fields)).status,429);
  assert.equal(sent.size,3);
});

test("relay without phone credentials remains available for older messaging clients", async t => {
  const db = createDatabase();
  t.after(() => db.close());
  const env = {DB:db,RELAY_ACCESS_KEY:token};
  const a = identity();
  const missing = await numberRequest(env,a,"status");
  assert.equal(missing.status,503);
  assert.deepEqual(await missing.json(),{error:"phone_directory_unconfigured"});
  assert.equal((await worker.fetch(request(a,[],[],token,randomUUID(),true),env)).status,200);
});

test("automatic access uses verified device signatures, discovers matches, and relays either direction without a family key", async t => {
  const {env} = phoneFixture(t);
  const a = identity(), b = identity(), hidden = identity();
  const status = await numberRequest(env,a,"status",{},randomUUID(),"");
  assert.deepEqual(await status.json(),{registered:false,discoverable:false});
  assert.equal((await worker.fetch(request(a,[],[],""),env)).status,403);
  assert.equal((await numberRequest(env,a,"contacts",{numbers:[bobNumber]},randomUUID(),"")).status,403);
  const hiddenNumber = "+905550001103";
  for (const [device, number, name, discoverable] of [
    [a,aliceNumber,"Ömer",false],[b,bobNumber,"Fatma",true],[hidden,hiddenNumber,"Test",false]
  ]) {
    const {challenge} = await startCode(env,device,number,name,"");
    const registered = await verifyCode(env,device,challenge,discoverable,"123456","");
    assert.equal(registered.status,200);
  }
  const frame = "closecells://mesaj/QUJD.REVG";
  const packet = {id:randomUUID(),to:b.id,frame};
  const unrelated = {id:randomUUID(),to:hidden.id,frame};
  const beforeDiscovery = await worker.fetch(request(a,[packet],[],""),env);
  assert.deepEqual((await beforeDiscovery.json()).accepted,[]);
  assert.equal((await worker.fetch(request(a,[packet],[],"wrong"),env)).status,401);
  const lookup = await numberRequest(env,a,"contacts",{
    numbers:[bobNumber,hiddenNumber,aliceNumber,bobNumber]
  },randomUUID(),"");
  assert.equal(lookup.status,200);
  const {contacts} = await lookup.json();
  assert.equal(contacts.length,1);
  assert.equal(contacts[0].number,bobNumber);
  assert.equal(contacts[0].contact.id,b.id);

  const sent = await worker.fetch(request(a,[unrelated,packet],[],""),env);
  assert.deepEqual((await sent.json()).accepted,[{to:b.id,id:packet.id}]);
  const received = await worker.fetch(request(b,[],[],"",randomUUID(),true),env);
  assert.equal((await received.json()).inbox[0].phoneContact.id,a.id);
  const ack = {id:packet.id,to:a.id,frame:"CC6-ACK:" + packet.id + ":QUJD"};
  const reply = await worker.fetch(request(b,[ack],[{from:a.id,id:packet.id}],""),env);
  assert.deepEqual((await reply.json()).accepted,[{to:a.id,id:packet.id}]);
  const confirmed = await worker.fetch(request(a,[],[],""),env);
  assert.deepEqual((await confirmed.json()).inbox,[{from:b.id,id:packet.id,frame:ack.frame}]);
});
