package com.closecells.app;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.os.Handler;
import android.util.Log;

// Android 8–11 use a separate, asynchronous hands-free (SCO) connection for calls.
final class LegacyCallAudio implements AutoCloseable {
    private final Context context;
    private final AudioManager audio;
    private final Handler main;
    private final Runnable refresh;
    private final boolean speakerBefore;
    private boolean requested;
    private boolean failed;
    private boolean connected;
    private boolean closed;
    private final Runnable timeout = this::connectionFailed;
    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (closed) return;
            if (BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(intent.getAction())) {
                failed = false;
                refresh.run();
                return;
            }
            if (!requested || isInitialStickyBroadcast()) return;
            int state = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, AudioManager.SCO_AUDIO_STATE_ERROR);
            if (state == AudioManager.SCO_AUDIO_STATE_CONNECTED) {
                onConnected();
            } else if (state == AudioManager.SCO_AUDIO_STATE_ERROR
                    || (state == AudioManager.SCO_AUDIO_STATE_DISCONNECTED && connected)) {
                connectionFailed();
            }
        }
    };

    LegacyCallAudio(Context context, AudioManager audio, Handler main, Runnable refresh) {
        this.context = context;
        this.audio = audio;
        this.main = main;
        this.refresh = refresh;
        speakerBefore = audio.isSpeakerphoneOn();
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED);
        filter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        context.registerReceiver(receiver, filter);
    }

    void select(boolean forceSpeaker, boolean preferSpeaker, boolean explicit) {
        boolean headset = handsFreeAvailable();
        if (!headset || explicit) failed = false;
        if (!forceSpeaker && headset && !failed) {
            audio.setSpeakerphoneOn(false);
            if (!requested) {
                requested = true;
                main.postDelayed(timeout, 8000);
                audio.startBluetoothSco();
                if (audio.isBluetoothScoOn()) onConnected();
            }
            return;
        }
        stopSco();
        audio.setSpeakerphoneOn(forceSpeaker || (preferSpeaker && !wiredHeadset()));
    }

    private boolean handsFreeAvailable() {
        if (!audio.isBluetoothScoAvailableOffCall()) return false;
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) return true;
        }
        try {
            BluetoothManager manager = context.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            return adapter != null && adapter.getProfileConnectionState(BluetoothProfile.HEADSET)
                    == BluetoothProfile.STATE_CONNECTED;
        } catch (SecurityException unavailable) {
            return false;
        }
    }

    private boolean wiredHeadset() {
        for (AudioDeviceInfo device : audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
            int type = device.getType();
            if (type == AudioDeviceInfo.TYPE_WIRED_HEADSET || type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES
                    || type == AudioDeviceInfo.TYPE_USB_HEADSET || type == AudioDeviceInfo.TYPE_USB_DEVICE) return true;
        }
        return false;
    }

    private void onConnected() {
        main.removeCallbacks(timeout);
        connected = true;
        audio.setBluetoothScoOn(true);
    }

    private void connectionFailed() {
        if (closed || !requested) return;
        failed = true;
        Log.w("CloseCellsCalls", "Bluetooth hands-free connection unavailable");
        refresh.run();
    }

    private void stopSco() {
        if (!requested) return;
        requested = false;
        connected = false;
        main.removeCallbacks(timeout);
        audio.setBluetoothScoOn(false);
        audio.stopBluetoothSco();
    }

    @Override public void close() {
        closed = true;
        context.unregisterReceiver(receiver);
        stopSco();
        audio.setSpeakerphoneOn(speakerBefore);
    }
}
