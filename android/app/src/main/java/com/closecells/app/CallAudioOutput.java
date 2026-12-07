package com.closecells.app;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Build;
import android.util.Log;

import java.util.List;
import java.util.function.Consumer;

final class CallAudioOutput implements AutoCloseable {
    private final AudioManager audio;
    private final Consumer<String> changed;
    private final boolean speakerBefore;
    private AudioManager.OnCommunicationDeviceChangedListener deviceListener;
    private Integer previousDeviceId;
    private boolean restoreOutput;
    private boolean closed;

    CallAudioOutput(AudioManager audio, Consumer<String> changed) {
        this.audio = audio;
        this.changed = changed;
        speakerBefore = Build.VERSION.SDK_INT < 31 && audio.isSpeakerphoneOn();
    }

    void start(Context context, boolean preferSpeaker) {
        restoreOutput = preferSpeaker;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                AudioManager.OnCommunicationDeviceChangedListener listener = this::deviceChanged;
                audio.addOnCommunicationDeviceChangedListener(context.getMainExecutor(), listener);
                deviceListener = listener;
                AudioDeviceInfo current = audio.getCommunicationDevice();
                if (preferSpeaker && (current == null || current.getType() == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)) {
                    selectSpeaker();
                }
            } else if (preferSpeaker && !audio.isWiredHeadsetOn() && !audio.isBluetoothScoOn()) {
                audio.setSpeakerphoneOn(true);
            }
        } catch (RuntimeException error) {
            Log.w("CloseCellsCalls", "Could not configure call audio output", error);
        }
    }

    private void deviceChanged(AudioDeviceInfo device) {
        if (!closed) changed.accept("");
    }

    boolean isSpeakerOn() {
        return Build.VERSION.SDK_INT >= 31
                ? isSpeaker(audio.getCommunicationDevice()) : audio.isSpeakerphoneOn();
    }

    void toggleSpeaker() {
        if (closed) return;
        boolean changedRoute = false;
        try {
            boolean enable = !isSpeakerOn();
            if (Build.VERSION.SDK_INT >= 31) {
                changedRoute = enable ? selectSpeaker() : restorePrivateDevice();
            } else {
                audio.setSpeakerphoneOn(enable);
                changedRoute = true;
            }
        } catch (RuntimeException error) {
            Log.w("CloseCellsCalls", "Could not change call audio output", error);
        }
        if (changedRoute) restoreOutput = true;
        changed.accept(changedRoute ? "" : "Ses çıkışı değiştirilemedi.");
    }

    private boolean selectSpeaker() {
        AudioDeviceInfo current = audio.getCommunicationDevice();
        if (current != null && !isSpeaker(current)) previousDeviceId = current.getId();
        for (AudioDeviceInfo device : audio.getAvailableCommunicationDevices()) {
            if (isSpeaker(device)) return audio.setCommunicationDevice(device);
        }
        return false;
    }

    private boolean restorePrivateDevice() {
        List<AudioDeviceInfo> available = audio.getAvailableCommunicationDevices();
        AudioDeviceInfo fallback = null;
        for (AudioDeviceInfo device : available) {
            if (isSpeaker(device)) continue;
            if (previousDeviceId != null && previousDeviceId == device.getId()) {
                return audio.setCommunicationDevice(device);
            }
            if (fallback == null || device.getType() == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE) {
                fallback = device;
            }
        }
        return fallback != null && audio.setCommunicationDevice(fallback);
    }

    private static boolean isSpeaker(AudioDeviceInfo device) {
        return device != null && (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                || device.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE);
    }

    @Override public void close() {
        closed = true;
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                if (deviceListener != null) audio.removeOnCommunicationDeviceChangedListener(deviceListener);
            } finally {
                if (restoreOutput) audio.clearCommunicationDevice();
            }
        } else if (restoreOutput) {
            audio.setSpeakerphoneOn(speakerBefore);
        }
    }
}
