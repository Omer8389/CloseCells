package com.closecells.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.Uri;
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
    private static final String PENDING = "phonebook-pending.";
    private static final int BATCH_SIZE = 60;
    private static final long REFRESH_MS = 10 * 60_000L;

    private final Activity activity;
    private final SharedPreferences state;
    private final Runnable changed;
    private final java.util.function.Consumer<String> openChat;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable refresh = this::refreshIfVisible;
    private long lastRefresh = -REFRESH_MS;
    private String scannedOrigin = "";
    private boolean busy;
    private boolean visible;
    private String requestedNumber;

    PhoneBook(Activity activity, SharedPreferences state, Runnable changed,
              java.util.function.Consumer<String> openChat) {
        this.activity = activity;
        this.state = state;
        this.changed = changed;
        this.openChat = openChat;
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
            notifyUser("Rehberden eşleştirmek için önce kendi numaranı CloseCells’e kaydet.");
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

    Map<String, String> pending() {
        Map<String, String> numbers = new LinkedHashMap<>();
        state.getAll().forEach((key, value) -> {
            if (key.startsWith(PENDING) && value instanceof String) {
                numbers.put(key.substring(PENDING.length()), (String) value);
            }
        });
        return numbers;
    }

    void deletePending(String number) {
        state.edit().remove(PENDING + number).apply();
        changed.run();
    }

    void saveContact(String number, String alias) throws IOException {
        if (PhoneDirectory.registered(state)
                && number.equals(state.getString(PhoneDirectory.REGISTERED_NUMBER, ""))) {
            throw new IOException("Kendi numaranı kişi olarak ekleyemezsin.");
        }
        for (Map.Entry<String, ?> entry : state.getAll().entrySet()) {
            if (!entry.getKey().startsWith(PhoneDirectory.LOCAL_NUMBER) || !number.equals(entry.getValue())) continue;
            String id = entry.getKey().substring(PhoneDirectory.LOCAL_NUMBER.length());
            if (!state.contains("contact." + id)) continue;
            if (!state.edit().putString("contact." + id, alias).remove(PENDING + number).commit()) {
                throw new IOException("Kişi kaydedilemedi.");
            }
            changed.run();
            openChat.accept(id);
            return;
        }
        if (!state.edit().putString(PENDING + number, alias).commit()) throw new IOException("Kişi kaydedilemedi.");
        changed.run();
        refreshNumber(number);
    }

    void refreshNumber(String number) {
        if (!PhoneDirectory.registered(state) || !InternetRelay.enabled(state)) {
            notifyUser("Kişi kaydedildi. Eşleşme için HTTPS’i açıp kendi numaranı kaydet.");
            return;
        }
        requestedNumber = number;
        refresh(true);
    }

    void refresh(boolean manual) {
        if (busy || !PhoneDirectory.registered(state) || !InternetRelay.enabled(state)) return;
        Map<String, String> saved = pending();
        String selected = requestedNumber;
        requestedNumber = null;
        boolean scanBook = selected == null && enabled();
        if (selected == null && !scanBook && saved.isEmpty()) return;
        if (selected != null && !saved.containsKey(selected)) return;
        String origin = InternetRelay.origin(state);
        long now = SystemClock.elapsedRealtime();
        if (!manual && origin.equals(scannedOrigin) && now - lastRefresh < REFRESH_MS) return;
        if (selected == null) {
            lastRefresh = now;
            scannedOrigin = origin;
        }
        busy = true;
        String access = state.getString(InternetRelay.ACCESS_KEY, "");
        ConnectivityManager connectivity = activity.getSystemService(ConnectivityManager.class);
        new Thread(() -> {
            try {
                Map<String, String> book = new LinkedHashMap<>();
                if (selected != null) book.put(selected, saved.get(selected));
                else {
                    book.putAll(saved);
                    if (scanBook) readNumbers().forEach(book::putIfAbsent);
                }
                List<String> numbers = new ArrayList<>(book.keySet());
                List<Match> matches = new ArrayList<>();
                for (int i = 0; i < numbers.size(); i += BATCH_SIZE) {
                    if ((scanBook && !enabled()) || !InternetRelay.enabled(state) || !InternetRelay.origin(state).equals(origin)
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
                activity.runOnUiThread(() -> finish(origin, access, matches, manual, scanBook, selected));
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    busy = false;
                    if (manual && !activity.isDestroyed()) {
                        notifyUser(error instanceof PhoneDirectory.RequestException ? error.getMessage()
                                : "Kişi eşleştirmesi tamamlanamadı. Daha sonra tekrar dene.");
                    }
                    nextRequest();
                });
            }
        }, "closecells-phonebook").start();
    }

    private static final String[] PHONE_COLUMNS = {
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
            ContactsContract.CommonDataKinds.Phone.NUMBER
    };

    Entry selectedContact(Uri uri) throws IOException {
        if (!"content".equals(uri.getScheme())) throw new IOException();
        try (Cursor cursor = activity.getContentResolver().query(uri, PHONE_COLUMNS, null, null, null)) {
            Entry entry = cursor != null && cursor.moveToFirst() ? readEntry(cursor, country()) : null;
            if (entry == null) throw new IOException();
            return entry;
        }
    }

    private Map<String, String> readNumbers() throws IOException {
        Map<String, String> namesByNumber = new LinkedHashMap<>();
        String country = country();
        try (Cursor cursor = activity.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                PHONE_COLUMNS, null, null, null)) {
            if (cursor == null) throw new IOException("Rehber açılamadı.");
            while (cursor.moveToNext()) {
                Entry entry = readEntry(cursor, country);
                if (entry != null) namesByNumber.putIfAbsent(entry.number, entry.label);
            }
        }
        return namesByNumber;
    }

    private static Entry readEntry(Cursor cursor, String country) {
        String number = cursor.getString(1);
        String text = cursor.getString(2);
        if (number == null && text != null) number = PhoneNumberUtils.formatNumberToE164(text, country);
        if (number == null) return null;
        try {
            number = PhoneDirectory.number(number);
        } catch (IOException invalid) {
            return null;
        }
        String label = cursor.getString(0);
        label = label == null ? "" : label.trim();
        return new Entry(number, PairingLink.validName(label) ? label : number);
    }

    private String country() {
        TelephonyManager phone = activity.getSystemService(TelephonyManager.class);
        String country = phone != null && activity.getPackageManager().hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
                ? phone.getSimCountryIso() : "";
        if (country == null || country.isEmpty()) country = Locale.getDefault().getCountry();
        if (country == null || country.isEmpty()) country = "TR";
        return country.toUpperCase(Locale.ROOT);
    }

    private void finish(String origin, String access, List<Match> matches, boolean manual,
                        boolean scanBook, String selected) {
        busy = false;
        if (activity.isDestroyed() || (scanBook && !enabled()) || !InternetRelay.enabled(state)
                || !InternetRelay.origin(state).equals(origin) || !PhoneDirectory.registered(state)
                || !state.getString(InternetRelay.ACCESS_KEY, "").equals(access)) {
            nextRequest();
            return;
        }
        int added = 0;
        String open = null;
        java.util.Set<String> handled = new java.util.HashSet<>();
        for (Match match : matches) {
            PhoneDirectory.Contact card = match.card;
            String pendingName = state.getString(PENDING + match.number, "");
            boolean savedManually = !pendingName.isEmpty();
            if (!handled.add(card.id) || (!savedManually && (selected != null
                    || state.getBoolean(SKIP + card.id, false) || state.contains("contact." + card.id)))) continue;
            try {
                SharedPreferences.Editor editor = state.edit();
                PhoneDirectory.assignNumber(state, editor, match.number, card.id);
                card.save(state, editor, savedManually ? pendingName : match.label);
                if (savedManually) editor.remove(PENDING + match.number).remove(SKIP + card.id);
                if (editor.commit()) {
                    added++;
                    if (match.number.equals(selected)) open = card.id;
                }
            } catch (IOException conflict) {
                if (match.number.equals(selected)) notifyUser(conflict.getMessage());
            }
        }
        if (added > 0) changed.run();
        if (selected != null) {
            if (open != null && visible) openChat.accept(open);
            else if (matches.isEmpty()) notifyUser("Kişi kaydedildi. CloseCells kaydı bulunduğunda sohbet açılabilir.");
        } else if (manual) {
            notifyUser(added > 0 ? added + " kişi rehberden eklendi."
                    : "Rehberde eklenecek yeni CloseCells kişisi bulunamadı.");
        }
        nextRequest();
    }

    private void nextRequest() {
        if (requestedNumber != null && !activity.isDestroyed()) refresh(true);
    }

    static final class Entry {
        final String number;
        final String label;
        Entry(String number, String label) {
            this.number = number;
            this.label = label;
        }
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
