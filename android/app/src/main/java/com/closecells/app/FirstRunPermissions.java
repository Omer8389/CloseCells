package com.closecells.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.NotificationManager;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Locale;

final class FirstRunPermissions {
    static final int REQUEST = 81;
    private static final String COMPLETE = "initial-permission-setup-v1";
    private static final String FULL_SCREEN_OFFERED = "full-screen-call-permission-offered";
    private static final String AUTOSTART_PENDING = "initial-autostart-pending";
    private static final String AUTOSTART_PATH =
            "Ayarlar → Uygulamalar → İzinler → Arka planda otomatik başlatma";

    private final Activity activity;
    private final SharedPreferences state;
    private AlertDialog dialog;
    private boolean requesting;

    FirstRunPermissions(Activity activity, SharedPreferences state) {
        this.activity = activity;
        this.state = state;
    }

    void resume(boolean fromLauncher) {
        if (!fromLauncher || requesting || (dialog != null && dialog.isShowing())) return;
        if (state.getBoolean(COMPLETE, false)) {
            if (!state.contains(BackgroundStartReceiver.ALLOWED)) showAutostart(false);
            else if (shouldOfferFullScreen()) showFullScreenStep(false);
        } else if (state.getBoolean(AUTOSTART_PENDING, false)) {
            next(true);
        } else {
            showOverview(true);
        }
    }

    void showOverview(boolean initial) {
        if (dialog != null && dialog.isShowing()) return;
        String text = "Bildirimler, ekran kapalıyken mesaj ve gelen arama uyarıları içindir. "
                + "Mikrofon sesli ve görüntülü görüşmeler için, kamera görüntülü görüşmeler için kullanılır.";
        if (initial) text += "\n\nSonraki adımda arka planda otomatik başlatmayı seçebilirsin.";
        boolean requestable = !missingPermissions(initial).isEmpty();
        boolean needsSettings = !notificationsEnabled() || !hasCallPermissions(activity, true);
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("Bildirim ve arama izinleri")
                .setMessage(text).setNegativeButton(initial ? "Daha sonra" : "Kapat", (d, which) -> {
                    if (initial) showAutostart(true);
                });
        if (requestable) {
            builder.setPositiveButton("İzinleri iste", (d, which) -> request(initial));
        } else if (!initial && needsSettings) {
            builder.setPositiveButton("Uygulama ayarlarını aç", (d, which) -> openAppSettings());
        } else {
            builder.setPositiveButton("Devam", (d, which) -> next(initial));
        }
        if (!initial) {
            builder.setNeutralButton("Otomatik başlatma", (d, which) -> showAutostart(false));
        }
        dialog = builder.setCancelable(!initial).show();
    }

    private void request(boolean initial) {
        ArrayList<String> missing = missingPermissions(initial);
        if (missing.isEmpty()) {
            next(initial);
            return;
        }
        requesting = true;
        if (initial) state.edit().putBoolean(AUTOSTART_PENDING, true).apply();
        SharedPreferences.Editor editor = state.edit();
        for (String permission : missing) editor.putBoolean(askedKey(permission), true);
        editor.apply();
        activity.requestPermissions(missing.toArray(new String[0]), REQUEST);
    }

    void result() {
        requesting = false;
        MessageService.refreshBadge();
        if (state.getBoolean(AUTOSTART_PENDING, false)) next(true);
    }

    private ArrayList<String> missingPermissions(boolean initial) {
        ArrayList<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) addMissing(missing, Manifest.permission.POST_NOTIFICATIONS, initial);
        addMissing(missing, Manifest.permission.RECORD_AUDIO, initial);
        addMissing(missing, Manifest.permission.CAMERA, initial);
        return missing;
    }

    private void addMissing(ArrayList<String> missing, String permission, boolean initial) {
        if (activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED
                && (initial || !state.getBoolean(askedKey(permission), false)
                    || activity.shouldShowRequestPermissionRationale(permission))) {
            missing.add(permission);
        }
    }

    private static String askedKey(String permission) {
        return Manifest.permission.POST_NOTIFICATIONS.equals(permission)
                ? "notification-permission-asked" : "permission-asked." + permission;
    }

    static boolean hasCallPermissions(Activity activity, boolean video) {
        return activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                && (!video || activity.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED);
    }

    private boolean notificationsEnabled() {
        return activity.getSystemService(NotificationManager.class).areNotificationsEnabled();
    }

    private void next(boolean initial) {
        if (initial && shouldOfferFullScreen()) showFullScreenStep(true);
        else if (initial || xiaomiDevice()) showAutostart(initial);
    }

    private boolean needsFullScreenAccess() {
        return Build.VERSION.SDK_INT >= 34
                && !activity.getSystemService(NotificationManager.class).canUseFullScreenIntent();
    }

    private boolean shouldOfferFullScreen() {
        return needsFullScreenAccess() && notificationsEnabled() && !state.getBoolean(FULL_SCREEN_OFFERED, false);
    }

    private void showFullScreenStep(boolean initial) {
        SharedPreferences.Editor editor = state.edit().putBoolean(FULL_SCREEN_OFFERED, true);
        if (initial) editor.putBoolean(AUTOSTART_PENDING, true);
        editor.apply();
        dialog = new AlertDialog.Builder(activity).setTitle("Kilit ekranı aramaları")
                .setMessage("Ekran kapalıyken Cevapla ve Reddet düğmelerinin açılması için "
                        + "CloseCells’in tam ekran bildirim iznini etkinleştir.")
                .setPositiveButton("Ayarı aç", null)
                .setNegativeButton(initial ? "Devam" : "Kapat", (d, which) -> { if (initial) next(true); })
                .setCancelable(!initial).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> openLockScreenSettings());
    }

    void openLockScreenSettings() {
        if (needsFullScreenAccess() && open(new Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                Uri.fromParts("package", activity.getPackageName(), null)))) return;
        if (!open(new Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, activity.getPackageName())
                .putExtra(Settings.EXTRA_CHANNEL_ID, MessageService.RING_CHANNEL))) openAppSettings();
    }

    private void showAutostart(boolean initial) {
        if (initial) state.edit().putBoolean(AUTOSTART_PENDING, true).apply();
        boolean xiaomi = xiaomiDevice();
        boolean alreadyAllowed = state.getBoolean(BackgroundStartReceiver.ALLOWED, false);
        String description = "Telefon yeniden açılıp kilidi ilk kez açıldığında CloseCells, "
                + "kayıtlı internet aktarımına arka planda yeniden bağlanabilir.";
        if (xiaomi) description += "\n\nSistem ayarındaki CloseCells anahtarını bir kez aç.\n\n" + AUTOSTART_PATH;
        AlertDialog.Builder builder = new AlertDialog.Builder(activity).setTitle("Arka planda otomatik başlatma")
                .setMessage(description).setPositiveButton(xiaomi ? "Ayarı aç" : "İzin ver", null)
                .setNegativeButton(alreadyAllowed ? "İzni kaldır" : "Şimdi değil",
                        (d, which) -> saveAutostart(initial, false));
        if (xiaomi) builder.setNeutralButton("Zaten açık", (d, which) -> saveAutostart(initial, true));
        dialog = builder.setCancelable(state.contains(BackgroundStartReceiver.ALLOWED)).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (xiaomi) {
                Intent intent = new Intent().setClassName("com.miui.securitycenter",
                        "com.miui.permcenter.autostart.AutoStartManagementActivity");
                if (!open(intent) && !open(appSettings())) return;
            }
            saveAutostart(initial, true);
            dialog.dismiss();
        });
    }

    private void saveAutostart(boolean initial, boolean allowed) {
        SharedPreferences.Editor editor = state.edit().putBoolean(BackgroundStartReceiver.ALLOWED, allowed);
        if (initial) editor.putBoolean(COMPLETE, true).remove(AUTOSTART_PENDING);
        editor.apply();
    }

    void openAppSettings() {
        open(appSettings());
    }

    private Intent appSettings() {
        return new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", activity.getPackageName(), null));
    }

    private boolean open(Intent intent) {
        try {
            activity.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            return false;
        }
    }

    private static boolean xiaomiDevice() {
        return xiaomi(Build.MANUFACTURER) || xiaomi(Build.BRAND);
    }

    private static boolean xiaomi(String name) {
        String value = name.toLowerCase(Locale.ROOT);
        return value.equals("xiaomi") || value.equals("redmi") || value.equals("poco");
    }
}
