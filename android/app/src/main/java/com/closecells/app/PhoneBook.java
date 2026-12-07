package com.closecells.app;

import android.app.Activity;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.widget.Toast;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

final class PhoneBook {
    private static final String PENDING = "phonebook-pending.";

    private final Activity activity;
    private final SharedPreferences state;
    private final Runnable changed;
    private final java.util.function.Consumer<String> openChat;
    private final LinkedHashSet<String> requestedNumbers = new LinkedHashSet<>();
    private String activeLookup;
    private boolean visible;

    PhoneBook(Activity activity, SharedPreferences state, Runnable changed,
              java.util.function.Consumer<String> openChat) {
        this.activity = activity;
        this.state = state;
        this.changed = changed;
        this.openChat = openChat;
    }

    void shown() {
        visible = true;
    }

    void hidden() {
        visible = false;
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
        requestedNumbers.remove(number);
        state.edit().remove(PENDING + number).apply();
        changed.run();
    }

    void refreshNumber(String number) {
        if (!PhoneDirectory.registered(state) || !InternetRelay.enabled(state)) {
            notifyUser("Bu kişiyi Davet ve eşleştirme ile ekleyebilirsin.");
            return;
        }
        if (number.equals(activeLookup) || !state.contains(PENDING + number)) return;
        requestedNumbers.add(number);
        nextRequest();
    }

    private void nextRequest() {
        if (activeLookup != null || requestedNumbers.isEmpty() || activity.isDestroyed()) return;
        if (!PhoneDirectory.registered(state) || !InternetRelay.enabled(state)) {
            requestedNumbers.clear();
            return;
        }
        String number = requestedNumbers.iterator().next();
        requestedNumbers.remove(number);
        activeLookup = number;
        String origin = InternetRelay.origin(state);
        String access = state.getString(InternetRelay.ACCESS_KEY, "");
        String registeredNumber = state.getString(PhoneDirectory.REGISTERED_NUMBER, "");
        ConnectivityManager connectivity = activity.getSystemService(ConnectivityManager.class);
        new Thread(() -> {
            PhoneDirectory.Contact contact = null;
            String failure = null;
            try {
                if (!InternetRelay.enabled(state)) throw new IOException("HTTPS aktarımı kapalı.");
                JSONObject response = InternetRelay.phone(connectivity, origin, access,
                        PhoneDirectory.request("lookup").put("number", number));
                contact = PhoneDirectory.Contact.read(response.getJSONObject("contact"));
            } catch (PhoneDirectory.RequestException error) {
                failure = error.getMessage();
            } catch (IOException | GeneralSecurityException | JSONException | SecurityException error) {
                failure = "Kişi eşleştirmesi tamamlanamadı. Daha sonra tekrar dene.";
            }
            PhoneDirectory.Contact match = contact;
            String message = failure;
            activity.runOnUiThread(() -> {
                activeLookup = null;
                if (activity.isDestroyed() || !InternetRelay.enabled(state) || !PhoneDirectory.registered(state)
                        || !origin.equals(InternetRelay.origin(state))
                        || !access.equals(state.getString(InternetRelay.ACCESS_KEY, ""))
                        || !registeredNumber.equals(state.getString(PhoneDirectory.REGISTERED_NUMBER, ""))) {
                    requestedNumbers.clear();
                    return;
                }
                finish(number, match, message);
                nextRequest();
            });
        }, "closecells-phone-lookup").start();
    }

    private void finish(String number, PhoneDirectory.Contact contact, String failure) {
        String alias = state.getString(PENDING + number, "");
        if (alias.isEmpty()) return;
        if (failure != null) {
            if (visible) notifyUser(failure);
            return;
        }
        try {
            SharedPreferences.Editor editor = state.edit();
            PhoneDirectory.assignNumber(state, editor, number, contact.id);
            contact.save(state, editor, alias);
            if (!editor.remove(PENDING + number).commit()) throw new IOException("Kişi kaydedilemedi.");
            changed.run();
            if (visible) openChat.accept(contact.id);
        } catch (IOException error) {
            if (visible) notifyUser(error.getMessage());
        }
    }

    private void notifyUser(String message) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show();
    }
}
