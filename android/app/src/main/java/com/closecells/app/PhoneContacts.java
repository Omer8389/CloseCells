package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.provider.ContactsContract;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.security.GeneralSecurityException;
import org.json.JSONException;
import org.json.JSONObject;

final class PhoneContacts {
    private static final int PICK_PHONE = 122;
    private static final String PROFILE = "profile-name";
    private static final String DISCOVERABLE = "phone-discoverable";
    private final Activity activity;
    private final SharedPreferences state;
    private final PhoneBook phoneBook;
    private final Runnable onRegistered;

    PhoneContacts(Activity activity, SharedPreferences state, PhoneBook phoneBook, Runnable onRegistered) {
        this.activity = activity;
        this.state = state;
        this.phoneBook = phoneBook;
        this.onRegistered = onRegistered;
    }

    void showAddContact() { showAddContact("", "", ""); }

    private void showAddContact(String initialName, String initialSurname, String initialNumber) {
        LinearLayout fields = fields();
        int nameType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS;
        EditText firstName = field(fields, "Ad", nameType, 40);
        EditText lastName = field(fields, "Soyadı (isteğe bağlı)", nameType, 40);
        EditText phone = field(fields, "Telefon numarası · +90", InputType.TYPE_CLASS_PHONE, 32);
        firstName.setText(initialName);
        lastName.setText(initialSurname);
        phone.setText(initialNumber);
        TextView feedback = feedback(fields);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Yeni kişi").setView(fields)
                .setNegativeButton("İptal", null).setPositiveButton("Kaydet", null)
                .setNeutralButton("Rehberden seç", (d, w) -> pickContact()).create();
        submit(dialog, () -> {
            String number = parseNumber(phone);
            if (number == null) return;
            String given = firstName.getText().toString().trim();
            String alias = (given + " " + lastName.getText()).trim();
            if (given.isEmpty() || !PairingLink.validName(alias)) {
                firstName.setError("Adı ve soyadı toplam en fazla 40 karakter gir.");
                return;
            }
            try {
                phoneBook.saveContact(number, alias);
                dialog.dismiss();
            } catch (IOException error) {
                feedback.setText(error.getMessage());
            }
        });
    }

    private void pickContact() {
        try {
            activity.startActivityForResult(new Intent(Intent.ACTION_PICK)
                    .setType(ContactsContract.CommonDataKinds.Phone.CONTENT_TYPE), PICK_PHONE);
        } catch (ActivityNotFoundException unavailable) {
            notice("Rehber seçicisi açılamadı. Numarayı elle girebilirsin.");
        }
    }

    boolean result(int request, int status, Intent intent) {
        if (request != PICK_PHONE) return false;
        if (status == Activity.RESULT_OK && intent != null && intent.getData() != null) {
            try {
                PhoneBook.Entry contact = phoneBook.selectedContact(intent.getData());
                showAddContact(contact.label, "", contact.number);
            } catch (IOException | SecurityException error) {
                notice("Rehberdeki numara okunamadı. Ülke koduyla elle ekleyebilirsin.");
            }
        }
        return true;
    }

    void showNumberSettings() {
        LinearLayout fields = fields();
        EditText name = field(fields, "CloseCells’te görünen adın", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 40);
        EditText phone = field(fields, "Kendi numaran · +90", InputType.TYPE_CLASS_PHONE, 32);
        name.setText(state.getString(PROFILE, ""));
        if (PhoneDirectory.registered(state)) phone.setText(state.getString(PhoneDirectory.REGISTERED_NUMBER, ""));
        CheckBox visible = new CheckBox(activity);
        visible.setText("Numaramı bilen CloseCells kullanıcıları beni bulup mesaj gönderebilsin");
        visible.setChecked(state.getBoolean(DISCOVERABLE, true));
        fields.addView(visible);
        TextView detail = feedback(fields);
        detail.setText("Numara bu cihazın CloseCells kimliğiyle eşleştirilir. Telefon hattı sahipliği doğrulanmaz.");
        TextView feedback = feedback(fields);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("CloseCells numaram").setView(fields)
                .setNegativeButton("İptal", null).setPositiveButton("Kaydet", null).create();
        submit(dialog, () -> {
            String number = parseNumber(phone);
            if (number == null) return;
            String profile = name.getText().toString().trim();
            if (!PairingLink.validName(profile)) {
                name.setError("CloseCells’te görünecek adını gir.");
                return;
            }
            register(dialog, feedback, number, profile, visible.isChecked());
        });
    }

    private void register(AlertDialog dialog, TextView feedback, String number, String name, boolean visible) {
        if (!InternetRelay.enabled(state)) {
            feedback.setText("Numaranı kaydetmek için HTTPS aktarımını aç.");
            return;
        }
        String origin = InternetRelay.origin(state);
        String access = state.getString(InternetRelay.ACCESS_KEY, "");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        feedback.setText("Numara kaydediliyor…");
        ConnectivityManager network = activity.getSystemService(ConnectivityManager.class);
        new Thread(() -> {
            String failure = null;
            try {
                JSONObject result = InternetRelay.phone(network, origin, access,
                        PhoneDirectory.registration(number, name, visible));
                if (!result.getBoolean("registered") || result.getBoolean("discoverable") != visible) {
                    throw new IOException();
                }
            } catch (IOException | GeneralSecurityException | JSONException | SecurityException error) {
                failure = error instanceof PhoneDirectory.RequestException ? error.getMessage() : InternetRelay.explain(error);
            }
            String status = failure;
            activity.runOnUiThread(() -> {
                if (activity.isDestroyed()) return;
                if (dialog.isShowing()) dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                if (!origin.equals(InternetRelay.origin(state)) || !access.equals(state.getString(InternetRelay.ACCESS_KEY, ""))) return;
                if (status != null) {
                    if (dialog.isShowing()) feedback.setText(status);
                    return;
                }
                SharedPreferences.Editor editor = state.edit().putString(PROFILE, name).putBoolean(DISCOVERABLE, visible)
                        .putString(PhoneDirectory.REGISTERED_ORIGIN, origin).putString(PhoneDirectory.REGISTERED_NUMBER, number);
                if (!editor.commit()) {
                    if (dialog.isShowing()) feedback.setText("Numara telefona kaydedilemedi.");
                    return;
                }
                dialog.dismiss();
                MessageService.sendQueued();
                onRegistered.run();
            });
        }, "closecells-register-number").start();
    }

    private void submit(AlertDialog dialog, Runnable action) {
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> action.run()));
        dialog.show();
    }

    private LinearLayout fields() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding / 2, padding, padding / 2);
        return layout;
    }

    private EditText field(LinearLayout layout, String hint, int inputType, int maxLength) {
        EditText field = new EditText(activity);
        field.setSingleLine(true);
        field.setHint(hint);
        field.setInputType(inputType);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(maxLength)});
        layout.addView(field);
        return field;
    }

    private TextView feedback(LinearLayout layout) {
        TextView text = new TextView(activity);
        text.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        layout.addView(text);
        return text;
    }

    private String parseNumber(EditText field) {
        try {
            return PhoneDirectory.number(field.getText().toString());
        } catch (IOException invalid) {
            field.setError(invalid.getMessage());
            return null;
        }
    }

    private void notice(String message) {
        new AlertDialog.Builder(activity).setMessage(message).setPositiveButton("Tamam", null).show();
    }
}
