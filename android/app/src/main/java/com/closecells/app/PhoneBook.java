package com.closecells.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.ContactsContract;
import android.telephony.PhoneNumberUtils;
import android.telephony.TelephonyManager;
import android.widget.Toast;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

final class PhoneBook {
    static final int PERMISSION_REQUEST = 121;
    static final String AUTO_ENABLED = "phonebook-auto";
    static final String SKIP = "phonebook-skip.";
    private static final int BATCH_SIZE = 60;
    private static final long REFRESH_MS = 10 * 60_000L;

    private final Activity activity;
    private final SharedPreferences state;
    private final Runnable changed;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::refreshIfVisible;
    private long lastRefresh = -REFRESH_MS;
    private String scannedOrigin = "";
    private boolean busy;
    private boolean visible;

    PhoneBook(Activity activity, SharedPreferences state, Runnable changed) {
        this.activity = activity;
        this.state = state;
        this.changed = changed;
    }

    void shown() {
        visible = true;
        timer.removeCallbacks(refresh);
        refreshIfVisible();
    }

    void hidden() {
        visible = false;
        timer.removeCallbacks(refresh);
    }

    private void refreshIfVisible() {
        if (!visible) return;
        refresh(false);
        timer.postDelayed(refresh, REFRESH_MS);
    }

    boolean enabled() {
        return state.getBoolean(AUTO_ENABLED, false)
                && activity.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED;
    }

    void setup() {
        if (!PhoneDirectory.registered(state)) {
            notifyUser("Rehberden eşleştirmek için önce kendi numaranı doğrula.");
            return;
        }
        if (enabled()) {
            new AlertDialog.Builder(activity).setTitle("Rehber eşleştirmesi açık")
                    .setNegativeButton("Kapat", null)
                    .setNeutralButton("Otomatik eşleştirmeyi durdur", (dialog, which) -> {
                        state.edit().putBoolean(AUTO_ENABLED, false).apply();
                        changed.run();
                    })
                    .setPositiveButton("Şimdi yenile", (dialog, which) -> refresh(true)).show();
            return;
        }
        new AlertDialog.Builder(activity).setTitle("Rehberde CloseCells kullananları bul")
                .setMessage("Eşleşmeleri bulmak için rehberdeki telefon numaraları CloseCells aktarıcısına HTTPS ile gönderilir. Rehberde yazdığın isimler telefonunda kalır.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Rehbere izin ver", (dialog, which) -> {
                    if (activity.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED) {
                        permissionResult(true);
                    } else {
                        activity.requestPermissions(new String[]{Manifest.permission.READ_CONTACTS}, PERMISSION_REQUEST);
                    }
                }).show();
    }

    void permissionResult(boolean granted) {
        if (!granted) {
            notifyUser("Rehber izni verildiğinde kişiler bulunabilir.");
            return;
        }
        state.edit().putBoolean(AUTO_ENABLED, true).apply();
        changed.run();
        refresh(true);
    }

    void refresh(boolean manual) {
        if (busy || !enabled() || !PhoneDirectory.registered(state) || !InternetRelay.enabled(state)) return;
        String origin = InternetRelay.origin(state);
        long now = SystemClock.elapsedRealtime();
        if (!manual && origin.equals(scannedOrigin) && now - lastRefresh < REFRESH_MS) return;
        lastRefresh = now;
        scannedOrigin = origin;
        busy = true;
        String access = state.getString(InternetRelay.ACCESS_KEY, "");
        ConnectivityManager connectivity = activity.getSystemService(ConnectivityManager.class);
        new Thread(() -> {
            try {
                Map<String, String> book = readNumbers();
                List<String> numbers = new ArrayList<>(book.keySet());
                List<Match> matches = new ArrayList<>();
                for (int i = 0; i < numbers.size(); i += BATCH_SIZE) {
                    if (!enabled() || !InternetRelay.enabled(state) || !InternetRelay.origin(state).equals(origin)
                            || !state.getString(InternetRelay.ACCESS_KEY, "").equals(access)) break;
                    List<String> group = numbers.subList(i, Math.min(numbers.size(), i + BATCH_SIZE));
                    JSONObject response = InternetRelay.phone(connectivity, origin, access,
                            PhoneDirectory.request("contacts").put("numbers", new JSONArray(group)));
                    JSONArray rows = response.getJSONArray("contacts");
                    if (rows.length() > group.size()) throw new IOException("Rehber eşleştirme yanıtı geçersiz.");
                    for (int n = 0; n < rows.length(); n++) {
                        JSONObject row = rows.getJSONObject(n);
                        String number = row.getString("number");
                        if (!group.contains(number)) throw new IOException("Rehber eşleştirme yanıtı geçersiz.");
                        matches.add(new Match(number, book.get(number),
                                PhoneDirectory.Contact.read(row.getJSONObject("contact"))));
                    }
                }
                activity.runOnUiThread(() -> finish(origin, access, matches, manual));
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    busy = false;
                    if (manual && !activity.isDestroyed()) {
                        notifyUser(error instanceof PhoneDirectory.RequestException
                                ? error.getMessage() : "Rehber eşleştirmesi tamamlanamadı. Daha sonra tekrar dene.");
                    }
                });
            }
        }, "closecells-phonebook").start();
    }

    private Map<String, String> readNumbers() throws IOException {
        String name = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME;
        String normal = ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER;
        String raw = ContactsContract.CommonDataKinds.Phone.NUMBER;
        Map<String, String> namesByNumber = new LinkedHashMap<>();
        String country = country();
        try (Cursor cursor = activity.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                new String[]{name, normal, raw}, null, null, null)) {
            if (cursor == null) throw new IOException("Rehber açılamadı.");
            while (cursor.moveToNext()) {
                String number = cursor.getString(1);
                String text = cursor.getString(2);
                if (number == null && text != null) number = PhoneNumberUtils.formatNumberToE164(text, country);
                if (number == null) continue;
                try { number = PhoneDirectory.number(number); }
                catch (IOException invalid) { continue; }
                String label = cursor.getString(0);
                label = label == null ? "" : label.trim();
                namesByNumber.putIfAbsent(number, PairingLink.validName(label) ? label : number);
            }
        }
        return namesByNumber;
    }

    private String country() {
        TelephonyManager phone = activity.getSystemService(TelephonyManager.class);
        String country = phone != null && activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
                ? phone.getSimCountryIso() : "";
        if (country == null || country.isEmpty()) country = Locale.getDefault().getCountry();
        if (country == null || country.isEmpty()) country = "TR";
        return country.toUpperCase(Locale.ROOT);
    }

    private void finish(String origin, String access, List<Match> matches, boolean manual) {
        busy = false;
        if (activity.isDestroyed() || !enabled() || !InternetRelay.enabled(state)
                || !InternetRelay.origin(state).equals(origin) || !PhoneDirectory.registered(state)
                || !state.getString(InternetRelay.ACCESS_KEY, "").equals(access)) return;
        int added = 0;
        java.util.Set<String> handled = new java.util.HashSet<>();
        for (Match match : matches) {
            PhoneDirectory.Contact card = match.card;
            if (!handled.add(card.id) || state.getBoolean(SKIP + card.id, false)
                    || state.contains("contact." + card.id)) continue;
            try {
                SharedPreferences.Editor editor = state.edit();
                PhoneDirectory.assignNumber(state, editor, match.number, card.id);
                card.save(state, editor, match.label);
                if (editor.commit()) added++;
            } catch (IOException conflict) {
                // Keep the stored identity until the user explicitly pairs with the new device.
            }
        }
        if (added > 0) changed.run();
        if (manual) notifyUser(added > 0 ? added + " kişi rehberden eklendi."
                : "Rehberde eklenecek yeni CloseCells kişisi bulunamadı.");
    }

    private void notifyUser(String message) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }

    private static final class Match {
        final String number;
        final String label;
        final PhoneDirectory.Contact card;
        Match(String number, String label, PhoneDirectory.Contact card) {
            this.number = number;
            this.label = label;
            this.card = card;
        }
    }
}
