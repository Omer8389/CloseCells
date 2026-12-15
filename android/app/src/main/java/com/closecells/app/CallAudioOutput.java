package com.closecells.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.List;
import java.util.function.Consumer;

final class CallAudioOutput implements AutoCloseable {
    static AudioAttributes voiceAttributes() {
        return new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    }

    private static final String TAG = "CloseCellsCalls";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final Consumer<String> changed;
    private final AudioFocusRequest focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(voiceAttributes())
            .setOnAudioFocusChangeListener(state -> {
                if (state == AudioManager.AUDIOFOCUS_GAIN) refreshDevices();
            }, main).build();
    private final AudioDeviceCallback devices = new AudioDeviceCallback() {
        @Override public void onAudioDevicesAdded(AudioDeviceInfo[] added) { refreshDevices(); }
        @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) { refreshDevices(); }
    };
    private AudioManager.OnCommunicationDeviceChangedListener deviceListener;
    private AudioDeviceInfo requestedDevice;
    private LegacyCallAudio legacy;
    private boolean video;
    private Boolean speakerChoice;
    private boolean closed;
    private int retries;
    private final Runnable retry = this::retryRoute;

    private void retryRoute() {
        if (closed) return;
        if (Build.VERSION.SDK_INT >= 31 && requestedDevice != null) {
            if (sameDevice(requestedDevice, audio.getCommunicationDevice())) return;
            requestedDevice = null;
            audio.clearCommunicationDevice();
        }
        route(false);
    }

    CallAudioOutput(AudioManager audio, Consumer<String> changed) {
        this.audio = audio;
        this.changed = changed;
    }

    void start(Context context, boolean video) {
        this.video = video;
        try {
            audio.requestAudioFocus(focus);
            if (Build.VERSION.SDK_INT >= 31) {
                deviceListener = this::deviceChanged;
                audio.addOnCommunicationDeviceChangedListener(context.getMainExecutor(), deviceListener);
            } else {
                legacy = new LegacyCallAudio(context, audio, main, this::refreshDevices);
            }
            audio.registerAudioDeviceCallback(devices, main);
        } catch (RuntimeException error) {
            Log.w(TAG, "Call device monitoring unavailable", error);
        }
        refreshDevices();
    }

    private void deviceChanged(AudioDeviceInfo device) {
        if (closed) return;
        if (requestedDevice != null && sameDevice(requestedDevice, device)) {
            main.removeCallbacks(retry);
            retries = 0;
        }
        changed.accept("");
    }

    private void refreshDevices() {
        if (closed) return;
        retries = 0;
        route(false);
    }

    boolean isSpeakerOn() {
        if (Build.VERSION.SDK_INT < 31) return audio.isSpeakerphoneOn();
        AudioDeviceInfo device = audio.getCommunicationDevice();
        return device != null && isSpeaker(device.getType());
    }

    void toggleSpeaker() {
        if (closed) return;
        speakerChoice = !isSpeakerOn();
        retries = 0;
        route(true);
    }

    private void route(boolean explicit) {
        if (closed) return;
        boolean selected = false;
        try {
            boolean preferSpeaker = speakerChoice == null ? video : speakerChoice;
            boolean forceSpeaker = Boolean.TRUE.equals(speakerChoice);
            if (Build.VERSION.SDK_INT >= 31) {
                selected = selectDevice(forceSpeaker, preferSpeaker);
            } else if (legacy != null) {
                legacy.select(forceSpeaker, preferSpeaker, explicit);
                selected = true;
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not select call audio device", error);
        }
        if (!selected && retries < 3) {
            main.removeCallbacks(retry);
            main.postDelayed(retry, 500L << retries++);
        }
        changed.accept(!selected && explicit ? "Ses çıkışı değiştirilemedi." : "");
    }

    private boolean selectDevice(boolean forceSpeaker, boolean preferSpeaker) {
        List<AudioDeviceInfo> available = audio.getAvailableCommunicationDevices();
        AudioDeviceInfo current = audio.getCommunicationDevice();
        AudioDeviceInfo best = null;
        int rank = 0;
        for (AudioDeviceInfo device : available) {
            int priority = priority(device.getType(), forceSpeaker, preferSpeaker);
            if (priority > rank || (priority == rank && priority > 0 && sameDevice(device, current))) {
                rank = priority;
                best = device;
            }
        }
        if (best == null) {
            main.removeCallbacks(retry);
            requestedDevice = null;
            audio.clearCommunicationDevice();
            return !forceSpeaker;
        }
        if (sameDevice(best, requestedDevice) && sameDevice(best, current)) return true;
        main.removeCallbacks(retry);
        // Android pairs the communication output with its microphone. Switching is asynchronous.
        boolean accepted = audio.setCommunicationDevice(best);
        requestedDevice = accepted ? best : null;
        if (!accepted) audio.clearCommunicationDevice();
        if (accepted && !sameDevice(best, current) && retries < 2) {
            retries++;
            main.postDelayed(retry, 10_000);
        }
        return accepted;
    }

    private static boolean sameDevice(AudioDeviceInfo a, AudioDeviceInfo b) {
        return b != null && a.getId() == b.getId() && a.getType() == b.getType();
    }

    static int priority(int type, boolean forceSpeaker, boolean preferSpeaker) {
        if (forceSpeaker) return isSpeaker(type) ? 1 : 0;
        return switch (type) {
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
                    AudioDeviceInfo.TYPE_HEARING_AID -> 4;
            case AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> 3;
            case AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> preferSpeaker ? 1 : 2;
            default -> isSpeaker(type) ? (preferSpeaker ? 2 : 1) : 0;
        };
    }

    private static boolean isSpeaker(int type) {
        return type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                || type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        main.removeCallbacks(retry);
        try {
            audio.unregisterAudioDeviceCallback(devices);
            if (Build.VERSION.SDK_INT >= 31 && deviceListener != null) {
                audio.removeOnCommunicationDeviceChangedListener(deviceListener);
            }
        } finally {
            try {
                if (Build.VERSION.SDK_INT >= 31) audio.clearCommunicationDevice();
                else if (legacy != null) legacy.close();
            } finally {
                audio.abandonAudioFocusRequest(focus);
            }
        }
    }
}
