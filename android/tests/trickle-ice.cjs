const assert = require("node:assert/strict");
const { spawnSync } = require("node:child_process");
const { RTCPeerConnection } = require("@roamhq/wrtc");
const { setTimeout: pause } = require("node:timers/promises");

function filter(description, mode) {
    const args = ["-cp", process.argv[3], "com.closecells.app.SdpProbe"];
    if (mode) args.push(mode);
    const result = spawnSync(process.argv[2], args, {
        input: description.sdp,
        encoding: "utf8"
    });
    assert.equal(result.status, 0, result.stderr);
    return {type: description.type, sdp: result.stdout};
}

function initial(description) {
    const filtered = filter(description);
    assert.ok(!filtered.sdp.includes("a=candidate:"));
    return filtered;
}

async function exchange(oneCandidateFrom, frame, {
    manual = false, tcp = false, stun = false, localOnly = false, deferOffer = false,
    candidateNetwork = stun ? "cellular" : "wifi", otherNetwork = "cellular"
} = {}) {
    const a = new RTCPeerConnection({iceServers: []});
    const b = new RTCPeerConnection({iceServers: []});
    let resolveCandidate;
    const candidateReady = new Promise(resolve => { resolveCandidate = resolve; });
    const candidatePeer = oneCandidateFrom === "offer" ? a : b;
    const candidateTarget = oneCandidateFrom === "offer" ? b : a;
    candidatePeer.onicecandidate = event => {
        const pattern = tcp ? / 1 tcp .* tcptype passive(?: |$)/i : / 1 udp /i;
        if (event.candidate && pattern.test(event.candidate.candidate)) resolveCandidate(event.candidate);
    };
    const channel = a.createDataChannel("closecells-messages");
    const exchanged = new Promise((resolve, reject) => {
        channel.onerror = reject;
        b.ondatachannel = event => {
            const responder = event.channel;
            responder.onmessage = received => responder.send("ACK " + received.data);
        };
        channel.onopen = () => channel.send(frame);
        channel.onmessage = received => resolve(received.data);
    });
    let deadline;
    try {
        const timedOut = new Promise((_, reject) => { deadline = setTimeout(() => {
            reject(new Error("No peer-to-peer data channel with candidate from " + oneCandidateFrom
                + " / " + a.iceConnectionState + " / " + b.iceConnectionState));
        }, 12000); });
        const packageDescription = async (description, side) => {
            const candidateFree = initial(description);
            if (!manual) return candidateFree;
            if (side !== oneCandidateFrom) return filter(candidateFree, otherNetwork);
            const candidate = await candidateReady;
            // Normalize the advertised address, then restore the reachable local test address.
            const actualAddress = candidate.candidate.split(" ")[4];
            const advertisedAddress = localOnly ? "192.168.1.5" : "8.8.4.4";
            let advertised = candidate.candidate.replace(actualAddress, advertisedAddress);
            let packetSdp = candidateFree.sdp;
            if (stun) {
                // Simulate a STUN-discovered endpoint on the socket reachable in this test.
                advertised = advertised.replace("typ host", "typ srflx raddr 100.64.1.3 rport 43210");
                packetSdp = packetSdp.replace("m=application 9 ", "m=application 43210 ");
            }
            const packet = filter({type: description.type, sdp: packetSdp + "a=" + advertised + "\r\n"},
                candidateNetwork);
            assert.ok(packet.sdp.includes(advertisedAddress));
            if (stun) {
                assert.ok(packet.sdp.includes("m=application 9 "));
                assert.ok(packet.sdp.includes("typ srflx raddr 0.0.0.0 rport 9"));
                assert.ok(!packet.sdp.includes("100.64.1.3"));
            }
            return {...packet, sdp: packet.sdp.replace(advertisedAddress, actualAddress)};
        };
        const run = async () => {
            await a.setLocalDescription(await a.createOffer());
            const offer = await packageDescription(a.localDescription, "offer");
            await b.setRemoteDescription(deferOffer ? initial(offer) : offer);
            await b.setLocalDescription(await b.createAnswer());
            const answer = await packageDescription(b.localDescription, "answer");
            if (deferOffer && oneCandidateFrom === "offer") {
                assert.equal(a.iceConnectionState, "new");
                assert.equal(b.iceConnectionState, "new");
                const sdpMid = offer.sdp.match(/^a=mid:(.+)$/m)[1].trim();
                const candidate = offer.sdp.match(/^a=(candidate:.+)$/m)[1].trim();
                await b.addIceCandidate({candidate, sdpMid, sdpMLineIndex: 0});
            }
            if (stun) await pause(2000);
            await a.setRemoteDescription(answer);
            if (manual) return exchanged;
            await pause(400);
            // The test's single loopback/private endpoint is reachable in this controlled network.
            const late = await candidateReady;
            await candidateTarget.addIceCandidate(late);
            return exchanged;
        };
        assert.equal(await Promise.race([run(), timedOut]), "ACK " + frame);
        if (tcp) {
            const stats = await a.getStats();
            const transport = [...stats.values()].find(row => row.type === "transport" && row.selectedCandidatePairId);
            assert.ok(transport, "Selected ICE transport");
            const pair = stats.get(transport.selectedCandidatePairId);
            assert.equal(stats.get(pair.localCandidateId).protocol, "tcp");
        }
        const scenario = deferOffer ? candidateNetwork + " / " + otherNetwork + " manual handoff, only "
            : localOnly ? "same-network private address, only "
            : stun ? "STUN candidate and delayed reply, only "
            : tcp ? "manual TCP, only " : manual ? "manual exchange, only " : "trickle ICE, delayed ";
        console.log("PASS: " + scenario
            + oneCandidateFrom + " candidate, data and receipt");
    } finally {
        clearTimeout(deadline);
        channel.close();
        a.close();
        b.close();
    }
}

(async () => {
    await require("./screen-camera.cjs")();
    await exchange("offer", "demo-frame");
    await exchange("answer", "demo-frame");
    await exchange("offer", "manual-frame", {manual: true});
    await exchange("answer", "manual-frame", {manual: true});
    await exchange("offer", "tcp-frame", {manual: true, tcp: true});
    await exchange("answer", "tcp-frame", {manual: true, tcp: true});
    await exchange("offer", "mobile-stun-frame", {manual: true, stun: true});
    await exchange("answer", "mobile-stun-frame", {manual: true, stun: true});
    await exchange("offer", "mobile-delayed-handoff", {manual: true, stun: true, deferOffer: true});
    await exchange("offer", "wifi-invites-cellular", {
        manual: true, stun: true, deferOffer: true, candidateNetwork: "wifi"
    });
    await exchange("offer", "cellular-invites-wifi", {
        manual: true, stun: true, deferOffer: true, otherNetwork: "wifi"
    });
    await exchange("answer", "wifi-answers-cellular", {
        manual: true, stun: true, deferOffer: true, candidateNetwork: "wifi"
    });
    await exchange("answer", "cellular-answers-wifi", {
        manual: true, stun: true, deferOffer: true, otherNetwork: "wifi"
    });
    await exchange("offer", "local-wifi-frame", {manual: true, localOnly: true});
    const data = Buffer.alloc(12 * 1024 + 37, 17).toString("base64url");
    await exchange("offer", "closecells://mesaj/a18." + data);
    process.exit(0);
})().catch(error => {
    console.error(error.message);
    process.exit(1);
});
