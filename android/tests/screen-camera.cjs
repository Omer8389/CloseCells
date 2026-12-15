const assert = require("node:assert/strict");
const { RTCPeerConnection, nonstandard: { RTCVideoSource, RTCVideoSink, RTCAudioSource } } = require("@roamhq/wrtc");
const { setTimeout: pause } = require("node:timers/promises");

// Match CallMedia's audio, camera, idle display order on both ends. Use distinct
// luma values to detect replaced, swapped, blank or frozen video on the receiver.
module.exports = async function screenCamera() {
    const opts = {iceServers: [], bundlePolicy: "max-bundle", sdpSemantics: "unified-plan"};
    const a = new RTCPeerConnection(opts);
    const b = new RTCPeerConnection(opts);
    const tracks = [], sinks = [], received = new Map();
    function add(source) {
        const track = source.createTrack();
        tracks.push(track);
        return track;
    }
    function configure(pc) {
        const camera = new RTCVideoSource();
        const idle = add(new RTCVideoSource());
        pc.addTrack(add(new RTCAudioSource()));
        pc.addTrack(add(camera));
        const sender = pc.addTrack(idle);
        return {camera, idle, sender};
    }
    function frame(source, y) {
        const width = 160, height = 120;
        const data = new Uint8ClampedArray(width * height * 3 / 2).fill(128);
        data.fill(y, 0, width * height);
        source.onFrame({width, height, data});
    }
    const local = configure(a);
    configure(b);
    b.ontrack = ({track, transceiver}) => {
        if (track.kind !== "video") return;
        const sink = new RTCVideoSink(track);
        sinks.push(sink);
        sink.onframe = ({frame}) => received.set(transceiver.mid, frame.data[0]);
    };
    const candidates = [];
    a.onicecandidate = ({candidate}) => { if (candidate) candidates.push(candidate); };
    try {
        const offer = await a.createOffer();
        await a.setLocalDescription(offer);
        await b.setRemoteDescription(offer);
        const answer = await b.createAnswer();
        await b.setLocalDescription(answer);
        await a.setRemoteDescription(answer);
        const mids = [...offer.sdp.matchAll(/^a=mid:([^\r\n]+)/gm)].map(m => m[1]);
        assert.equal(mids.length, 3);
        assert.equal(sinks.length, 2);
        let display = new RTCVideoSource();
        async function check(cameraY, displayY) {
            received.clear();
            for (let i = 0; i < 120; i++) {
                while (candidates.length) await b.addIceCandidate(candidates.shift());
                frame(local.camera, cameraY);
                if (displayY) frame(display, displayY);
                await pause(50);
                if (Math.abs(received.get(mids[1]) - cameraY) < 8 &&
                        (!displayY || Math.abs(received.get(mids[2]) - displayY) < 8)) return;
            }
            assert.fail("Missing or misrouted camera/display frames: " + JSON.stringify([...received]));
        }
        await check(48, 0);
        await local.sender.replaceTrack(add(display));
        await check(80, 196);
        await local.sender.replaceTrack(local.idle);
        await check(112, 0);
        display = new RTCVideoSource();
        await local.sender.replaceTrack(add(display));
        await check(64, 160);
        console.log("Camera and display frames received on separate video tracks across two shares.");
    } finally {
        sinks.forEach(s => s.stop());
        tracks.forEach(t => t.stop());
        a.close();
        b.close();
    }
};
