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
function request(person, outgoing = [], received = [], access = token, nonce = randomUUID()) {
  const body = JSON.stringify({time:Date.now(),nonce,outgoing,received});
  const signature = createSign("sha256").update("CloseCells relay v1\n" + body)
    .sign(person.privateKey).toString("base64url");
  return new Request("https://relay.example/v1/sync", {
    method:"POST", body, headers:{"Authorization":"Bearer " + access,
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
