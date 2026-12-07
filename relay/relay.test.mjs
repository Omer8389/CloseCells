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
  return {DB:db, RELAY_ACCESS_KEY:token, PHONE_DIRECTORY_KEY:"test-directory-secret-that-is-at-least-43-characters"};
}

function numberRequest(env, person, action, fields = {}, access = "") {
  return worker.fetch(signedRequest(person, "/v1/phone", {action,...fields}, access), env);
}

function encryptionKey() {
  const {publicKey} = generateKeyPairSync("rsa", {modulusLength:2048});
  return publicKey.export({type:"spki",format:"der"}).toString("base64url");
}

async function registerNumber(env, device, number, name, discoverable, encryption = encryptionKey()) {
  return numberRequest(env,device,"register",{number,name,discoverable,encryption});
}

test("only the signed device can remove its number registration and the number can be registered again", async t => {
  const env = phoneFixture(t);
  const old = identity(), fresh = identity(), peer = identity();
  const encryption = encryptionKey();
  assert.equal((await registerNumber(env,old,aliceNumber,"Ömer",true,encryption)).status,200);
  assert.equal((await registerNumber(env,peer,bobNumber,"Fatma",true,encryption)).status,200);
  assert.equal((await numberRequest(env,peer,"lookup",{number:aliceNumber})).status,200);
  assert.deepEqual(await (await numberRequest(env,fresh,"unregister",{number:aliceNumber})).json(),{registered:false});
  assert.equal((await registerNumber(env,fresh,aliceNumber,"Ömer",true,encryption)).status,409);
  assert.deepEqual(await (await numberRequest(env,old,"unregister")).json(),{registered:false});
  assert.deepEqual(await (await numberRequest(env,old,"unregister")).json(),{registered:false});
  assert.equal(env.DB.prepare("SELECT count(*) AS count FROM phone_links").bind().first().count,0);
  assert.equal((await numberRequest(env,peer,"lookup",{number:aliceNumber})).status,404);
  assert.equal((await registerNumber(env,fresh,aliceNumber,"Ömer",true,encryption)).status,200);
});

test("self-registration pins a number to one signed device and does not overwrite the owner", async t => {
  const env = phoneFixture(t);
  const a = identity(), b = identity();
  const encryption = encryptionKey();
  assert.equal((await registerNumber(env,a,"05550001101","Ömer",true,encryption)).status,400);
  assert.equal((await registerNumber(env,a,aliceNumber,"Ömer",true,"invalid")).status,400);
  assert.equal((await registerNumber(env,a,aliceNumber,"Ömer",true,encryption)).status,200);
  assert.equal((await registerNumber(env,b,aliceNumber,"Other",true,encryptionKey())).status,409);
  assert.equal((await registerNumber(env,a,aliceNumber,"Ömer",true,encryptionKey())).status,409);
  assert.deepEqual(await (await registerNumber(env,a,aliceNumber,"Ömer K",false,encryption)).json(),
    {registered:true,discoverable:false});
  const entries = env.DB.prepare("SELECT * FROM phone_directory").bind().all().results;
  assert.equal(entries.length,1);
  assert.equal(entries[0].device,a.id);
  assert.equal(entries[0].signing_key,a.key);
  assert.equal(entries[0].encryption_key,encryption);
  assert.equal(entries[0].display_name,"Ömer K");
  assert.ok(!JSON.stringify(entries).includes(aliceNumber));
});

test("lookup respects discoverability and supplies only the discovered device's public keys", async t => {
  const env = phoneFixture(t);
  const a = identity(), b = identity(), outsider = identity();
  const aKey = encryptionKey(), bKey = encryptionKey();
  assert.equal((await registerNumber(env,a,aliceNumber,"Ömer",false,aKey)).status,200);
  assert.equal((await registerNumber(env,b,bobNumber,"Fatma",true,bKey)).status,200);
  assert.equal((await numberRequest(env,outsider,"lookup",{number:bobNumber})).status,403);
  assert.equal((await numberRequest(env,b,"lookup",{number:aliceNumber})).status,404);
  const found = await (await numberRequest(env,a,"lookup",{number:bobNumber})).json();
  assert.deepEqual(found.contact,{id:b.id,name:"Fatma",signing:b.key,encryption:bKey});
  assert.equal((await numberRequest(env,b,"visibility",{discoverable:false})).status,200);
  assert.equal((await numberRequest(env,a,"lookup",{number:bobNumber})).status,404);
});

test("relay without phone credentials remains available for older messaging clients", async t => {
  const db = createDatabase();
  t.after(() => db.close());
  const env = {DB:db,RELAY_ACCESS_KEY:token};
  const a = identity();
  const missing = await numberRequest(env,a,"status",{},token);
  assert.equal(missing.status,503);
  assert.deepEqual(await missing.json(),{error:"phone_directory_unconfigured"});
  assert.equal((await worker.fetch(request(a,[],[],token,randomUUID(),true),env)).status,200);
});

test("automatic access uses registered device signatures, discovers matches, and relays either direction without a family key", async t => {
  const env = phoneFixture(t);
  const a = identity(), b = identity(), hidden = identity();
  const status = await numberRequest(env,a,"status");
  assert.deepEqual(await status.json(),{registered:false,discoverable:false});
  assert.equal((await worker.fetch(request(a,[],[],""),env)).status,403);
  assert.equal((await numberRequest(env,a,"contacts",{numbers:[bobNumber]})).status,403);
  const hiddenNumber = "+905550001103";
  for (const [device, number, name, discoverable] of [
    [a,aliceNumber,"Ömer",false],[b,bobNumber,"Fatma",true],[hidden,hiddenNumber,"Test",false]
  ]) {
    assert.equal((await registerNumber(env,device,number,name,discoverable)).status,200);
  }
  const frame = "closecells://mesaj/QUJD.REVG";
  const packet = {id:randomUUID(),to:b.id,frame};
  const unrelated = {id:randomUUID(),to:hidden.id,frame};
  const beforeDiscovery = await worker.fetch(request(a,[packet],[],""),env);
  assert.deepEqual((await beforeDiscovery.json()).accepted,[]);
  assert.equal((await worker.fetch(request(a,[packet],[],"wrong"),env)).status,401);
  const lookup = await numberRequest(env,a,"contacts",{
    numbers:[bobNumber,hiddenNumber,aliceNumber,bobNumber]
  });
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
