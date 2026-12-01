const assert = require("node:assert/strict");
const { spawnSync } = require("node:child_process");
const { RTCPeerConnection } = require("@roamhq/wrtc");
const { setTimeout: pause } = require("node:timers/promises");

function initial(description) {
    const result = spawnSync(process.argv[2], ["-cp", process.argv[3], "com.closecells.app.SdpProbe"], {
        input: description.sdp,
        encoding: "utf8"
    });
    assert.equal(result.status, 0, result.stderr);
    assert.ok(!result.stdout.includes("a=candidate:"));
    return {type: description.type, sdp: result.stdout};
}

async function exchange(oneCandidateFrom, frame) {
    const a = new RTCPeerConnection({iceServers: []});
    const b = new RTCPeerConnection({iceServers: []});
    let resolveCandidate;
    const candidateReady = new Promise(resolve => { resolveCandidate = resolve; });
    const candidatePeer = oneCandidateFrom === "offer" ? a : b;
    const candidateTarget = oneCandidateFrom === "offer" ? b : a;
    candidatePeer.onicecandidate = event => {
        if (event.candidate && / 1 udp /i.test(event.candidate.candidate)) resolveCandidate(event.candidate);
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
        const run = async () => {
            await a.setLocalDescription(await a.createOffer());
            await b.setRemoteDescription(initial(a.localDescription));
            await b.setLocalDescription(await b.createAnswer());
            await a.setRemoteDescription(initial(b.localDescription));
            await pause(400);
            // The test's single loopback/private endpoint is reachable in this controlled network.
            const late = await candidateReady;
            await candidateTarget.addIceCandidate(late);
            return exchanged;
        };
        assert.equal(await Promise.race([run(), timedOut]), "ACK " + frame);
        console.log("PASS: candidate-free offer/answer with delayed " + oneCandidateFrom + " candidate, data and receipt");
    } finally {
        clearTimeout(deadline);
        channel.close();
        a.close();
        b.close();
    }
}

(async () => {
    await exchange("offer", "demo-frame");
    await exchange("answer", "demo-frame");
    const data = Buffer.alloc(12 * 1024 + 37, 17).toString("base64url");
    await exchange("offer", "closecells://mesaj/a18." + data);
    process.exit(0);
})().catch(error => {
    console.error(error.message);
    process.exit(1);
});
