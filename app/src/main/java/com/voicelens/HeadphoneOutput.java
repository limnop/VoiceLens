package com.voicelens;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class HeadphoneOutput {
    static final AudioAttributes SPEECH = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build();

    private final Context context;
    final AudioManager audio;

    HeadphoneOutput(Context context) {
        this.context = context;
        audio = context.getSystemService(AudioManager.class);
    }

    Set<Integer> available(boolean strict) {
        if (Build.VERSION.SDK_INT >= 33) {
            return headphoneIds(audio.getAudioDevicesForAttributes(SPEECH), strict, true);
        }
        // Before API 33 Android only exposes connected outputs until the track starts.
        return headphoneIds(Arrays.asList(audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)), strict, false);
    }

    List<AudioDeviceInfo> routed(AudioTrack track) {
        if (Build.VERSION.SDK_INT >= 36) return track.getRoutedDevices();
        AudioDeviceInfo device = track.getRoutedDevice();
        return device == null ? Collections.emptyList() : Collections.singletonList(device);
    }

    Set<Integer> headphoneIds(List<AudioDeviceInfo> devices, boolean strict, boolean entireRoute) {
        Set<Integer> ids = new HashSet<>();
        for (AudioDeviceInfo device : devices) {
            if (isHeadphone(device, strict)) {
                ids.add(device.getId());
            } else if (entireRoute) {
                return Collections.emptySet();
            }
        }
        return ids;
    }

    private boolean isHeadphone(AudioDeviceInfo device, boolean strict) {
        int type = device.getType();
        if (type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
            return !strict || isClassicHeadset(device.getAddress());
        }
        return type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || type == AudioDeviceInfo.TYPE_WIRED_HEADSET
                || type == AudioDeviceInfo.TYPE_USB_HEADSET || type == AudioDeviceInfo.TYPE_BLE_HEADSET
                || type == AudioDeviceInfo.TYPE_HEARING_AID;
    }

    private boolean isClassicHeadset(String address) {
        // Classic Bluetooth routes also represent speakers and car audio.
        if (!BluetoothAdapter.checkBluetoothAddress(address)
                || (Build.VERSION.SDK_INT >= 31 && context.checkSelfPermission(
                Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)) {
            return false;
        }
        try {
            BluetoothManager manager = context.getSystemService(BluetoothManager.class);
            BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
            BluetoothClass deviceClass = adapter == null ? null
                    : adapter.getRemoteDevice(address).getBluetoothClass();
            return deviceClass != null && switch (deviceClass.getDeviceClass()) {
                case BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
                        BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET -> true;
                default -> false;
            };
        } catch (SecurityException error) {
            return false;
        }
    }
}
