import assert from 'node:assert/strict';
import { test } from 'node:test';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, resolve } from 'node:path';
import { pathToFileURL } from 'node:url';
import * as p from '../web/protocol.mjs';
import { Session } from '../web/session.mjs';

const android = process.env.CLOSECELLS_ANDROID_CLASSES;
const relay = process.env.CLOSECELLS_RELAY;
const access = 'closecells-test-only-family-key';
const iosA = p.makeIdentity();
const iosB = p.makeIdentity();

function phone(identity, transport = () => {}) {
    let stored = '';
    return async (op, value) => {
        if (op === 'identity.load') return JSON.stringify(identity);
        if (op === 'state.load') return stored;
        if (op === 'state.save') { stored = value; return true; }
        if (op === 'sync') return transport(value);
        throw new Error(`Unexpected operation ${op}`);
    };
}
async function relayFixture(t) {
    const worker = (await import(pathToFileURL(resolve(relay, 'worker.mjs')).href)).default;
    const {createDatabase} = await import(pathToFileURL(resolve(relay, 'serve.mjs')).href);
    const env = { DB: createDatabase(), RELAY_ACCESS_KEY: access };
    t.after(() => env.DB.close());
    return async fields => {
        const req = new Request('https://relay.example/v1/sync', { method:'POST', body:fields.body,
            headers: { Authorization:`Bearer ${fields.access ?? access}`, 'X-CloseCells-Key':fields.key,
                'X-CloseCells-Signature': fields.signature } });
        const result = await worker.fetch(req, env);
        assert.equal(result.status, 200);
        return result.json();
    };
}

test('iPhone protocol round trip validates both directions, Turkish names and exact settings format', () => {
    const frameA = p.makeInvite('Ömer 👋', iosA);
    const invite = p.readInvite(frameA);
    const response = p.readInvite(p.makeInvite('Ayşe', iosB, Date.now(), invite));
    assert.equal(invite.name, 'Ömer 👋');
    assert.ok(p.answers(response, invite));
    assert.ok(p.checkInviteReceipt(p.makeInviteReceipt(response, iosA), response, invite));
    const sent = p.makeMessage('Merhaba, dünya! 🧿', iosA, response);
    const opened = p.openMessage(sent.frame, iosB, invite);
    assert.equal(opened.text, 'Merhaba, dünya! 🧿');
    assert.ok(p.checkDelivery(p.makeDelivery(opened, iosB), sent, iosA, response));
    assert.throws(() => p.openMessage(sent.frame, iosA, invite));
    assert.deepEqual(p.readSettingsFile(`CloseCells İnternet Ayarları\n\nHTTPS servis adresi\nhttps://relay.example\n\nAile erişim anahtarı\n${access}\n`),
        { origin:'https://relay.example', access });
});

test('iPhone to iPhone uses the real relay contract with persistent outgoing messages and signed receipts', { skip: !relay }, async t => {
    const transport = await relayFixture(t);
    const aliceBridge = phone(iosA, transport), bobBridge = phone(iosB, transport);
    let alice = await Session.open(aliceBridge);
    const bob = await Session.open(bobBridge);
    for (const [device,name] of [[alice,'Ömer'],[bob,'Ayşe']]) {
        await device.saveProfile(name);
        await device.saveSettings({ origin:'https://relay.example', access });
    }
    const invite = bob.inspectFile(await alice.invite());
    const response = alice.inspectFile(await bob.accept(invite));
    const receipt = bob.inspectFile(await alice.confirm(response));
    await bob.pair(receipt);
    await alice.send(bob.identity.id, 'iPhone → iPhone');
    alice = await Session.open(aliceBridge);
    await alice.sync();
    await bob.sync();
    await alice.sync();
    await bob.sync();
    await alice.sync();
    assert.equal(bob.state.messages[alice.identity.id].length, 1);
    assert.equal(bob.state.messages[alice.identity.id][0].text, 'iPhone → iPhone');
    assert.equal(alice.state.messages[bob.identity.id][0].delivered, true);
    await bob.send(alice.identity.id, 'Aldım');
    await bob.sync(); await alice.sync(); await alice.sync(); await bob.sync();
    assert.equal(alice.state.messages[bob.identity.id].at(-1).text, 'Aldım');
    assert.equal(bob.state.messages[alice.identity.id].at(-1).delivered, true);
});

test('Android 0.60 Java protocol and iPhone client pair, send and verify acknowledgements in both directions',
    { skip: !android || !relay }, async t => {
    const work = mkdtempSync(resolve(tmpdir(), 'closecells-android-'));
    t.after(() => rmSync(work,{recursive:true,force:true}));
    const jdk = process.env.JAVA_HOME;
    const java = jdk ? resolve(jdk,'bin/java') : 'java';
    const javac = jdk ? resolve(jdk,'bin/javac') : 'javac';
    execFileSync(javac,['-cp',android,'-d',work,new URL('AndroidProbe.java',import.meta.url).pathname]);
    const execute = (operation, ...args) => execFileSync(java,
        ['-cp',`${work}${delimiter}${android}`,'com.closecells.app.AndroidProbe',operation,...args],{encoding:'utf8'}).trim().split('\n');
    const keys = execute('keys');
    const transport = await relayFixture(t);
    const apple = await Session.open(phone(iosA,transport));
    await apple.saveProfile('iPhone Ömer 🧿');
    await apple.saveSettings({ origin:'https://relay.example', access });
    const appleInvite = p.readInviteFile(await apple.invite());
    const [androidResponse] = execute('respond',...keys,'Android Ayşe 👋',appleInvite);
    const appleAck = p.readInviteFile(await apple.confirm(apple.inspectFile(p.inviteFile(androidResponse))));
    assert.deepEqual(execute('check-invite-receipt',...keys,appleInvite,androidResponse,appleAck), ['true']);
    const person = p.readInvite(androidResponse);
    await apple.send(person.id,'Merhaba Android 👋');
    const sent = Object.values(apple.state.outbox)[0];
    await apple.sync();
    const signAsAndroid = async (outgoing, received) => {
        const {createPrivateKey,sign,randomUUID} = await import('node:crypto');
        const body = JSON.stringify({time:Date.now(),nonce:randomUUID(),outgoing,received});
        const privateKey = createPrivateKey({key:Buffer.from(keys[1],'base64url'),format:'der',type:'pkcs8'});
        return transport({body,key:keys[0],signature:sign('sha256',Buffer.from(`CloseCells relay v1\n${body}`),privateKey).toString('base64url')});
    };
    const inbox = (await signAsAndroid([],[])).inbox;
    assert.equal(inbox[0].frame,sent.frame);
    const [text, receipt] = execute('open',...keys,appleInvite,inbox[0].frame);
    assert.equal(text,'Merhaba Android 👋');
    const [id,frame] = execute('message',...keys,appleInvite,'Android yanıtı ü');
    await signAsAndroid([{to:iosA.id,id:sent.id,frame:receipt},{to:iosA.id,id,frame}],[{from:iosA.id,id:sent.id}]);
    await apple.sync(); await apple.sync();
    const androidInbox = (await signAsAndroid([],[])).inbox;
    const delivered = androidInbox.find(item => item.id === id && item.frame.startsWith(p.deliveryPrefix));
    assert.ok(delivered);
    assert.deepEqual(execute('check-delivery',...keys,appleInvite,frame,delivered.frame),['true']);
    assert.equal(apple.state.messages[person.id].at(-1).text,'Android yanıtı ü');
    assert.equal(apple.state.messages[person.id][0].delivered,true);

    const receiver = await Session.open(phone(iosB, transport));
    await receiver.saveProfile('iPhone alıcı');
    const [oldInvite] = execute('invite', ...keys, 'Android davetçi');
    const accepted = p.readInviteFile(await receiver.accept(receiver.inspectFile(p.inviteFile(oldInvite))));
    const [oldConfirmation] = execute('invite-receipt', ...keys, accepted);
    assert.equal(await receiver.pair(receiver.inspectFile(p.inviteFile(oldConfirmation))), person.id);
});
