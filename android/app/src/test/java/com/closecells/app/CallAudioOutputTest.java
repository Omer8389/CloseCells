package com.closecells.app;

import android.media.AudioDeviceInfo;

import org.junit.Test;

import static org.junit.Assert.*;

public final class CallAudioOutputTest {
    @Test public void pairedCallHeadsetsTakePriorityInAudioAndVideo() {
        for (boolean video : new boolean[]{false, true}) {
            int speaker = CallAudioOutput.priority(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, false, video);
            int ear = CallAudioOutput.priority(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, false, video);
            assertEquals(video, speaker > ear);
            int wired = CallAudioOutput.priority(AudioDeviceInfo.TYPE_WIRED_HEADSET, false, video);
            assertTrue(wired > Math.max(speaker, ear));
            assertTrue(CallAudioOutput.priority(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, false, video) > wired);
            assertTrue(CallAudioOutput.priority(AudioDeviceInfo.TYPE_BLE_HEADSET, false, video) > wired);
            assertEquals(0, CallAudioOutput.priority(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, false, video));
        }
    }

    @Test public void manualSpeakerSelectionOverridesHeadsetsUntilToggledOff() {
        assertTrue(CallAudioOutput.priority(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, true, true) > 0);
        assertEquals(0, CallAudioOutput.priority(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, true, true));
        assertEquals(0, CallAudioOutput.priority(AudioDeviceInfo.TYPE_BLE_HEADSET, true, true));
        assertTrue(CallAudioOutput.priority(AudioDeviceInfo.TYPE_BLE_HEADSET, false, false)
                > CallAudioOutput.priority(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, false, false));
    }
}
