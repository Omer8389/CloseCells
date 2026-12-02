package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.text.InputFilter;
import android.text.InputType;
import android.view.View;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

final class PhoneContacts {
    private static final String PENDING = "phone-directory-challenge";
    private static final String PENDING_ORIGIN = "phone-directory-challenge-origin";
    private static final String PENDING_NUMBER = "phone-directory-challenge-number";
    private static final String PENDING_EXPIRES = "phone-directory-challenge-expires";
    private final Activity activity;
    private final SharedPreferences state;
    private final Consumer<String> openChat;
    private final Runnable onRegistered;

    PhoneContacts(Activity activity, SharedPreferences state, Consumer<String> openChat, Runnable onRegistered) {
        this.activity = activity;
        this.state = state;
        this.openChat = openChat;
        this.onRegistered = onRegistered;
    }

    void showAddContact() {
        if (!requireRelay()) return;
        LinearLayout fields = fields();
        EditText phone = field(fields, "+90 5XX XXX XX XX", InputType.TYPE_CLASS_PHONE, 32);
        EditText name = field(fields, "Bu telefonda görünecek isim", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_WORDS, 40);
        TextView feedback = feedback(fields);
        AlertDialog dialog = dialog("Numarayla kişi ekle", fields, "Kaydet ve sohbeti aç");
        onSubmit(dialog, feedback, () -> {
            String number = parseNumber(phone);
            if (number == null) return;
            String alias = name.getText().toString().trim();
            if (!PairingLink.validName(alias)) {
                name.setError("Bir isim gir.");
                return;
            }
            send(dialog, feedback, () -> PhoneDirectory.request("lookup").put("number", number), response -> {
                PhoneDirectory.Contact contact = PhoneDirectory.Contact.read(response.getJSONObject("contact"));
                SharedPreferences.Editor editor = state.edit();
                PhoneDirectory.assignNumber(state, editor, number, contact.id);
                contact.save(state, editor, alias);
                store(editor.remove(PhoneBook.SKIP + contact.id));
                dialog.dismiss();
                openChat.accept(contact.id);
            });
        });
    }

    void showNumberSettings() {
        if (!requireRelay()) return;
        String origin = origin();
        String pending = state.getString(PENDING, "");
        if (ChatContent.uuid(pending) && origin.equals(state.getString(PENDING_ORIGIN, ""))
                && state.getLong(PENDING_EXPIRES, 0) > System.currentTimeMillis()) {
            showVerification(pending, state.getString(PENDING_NUMBER, ""));
            return;
        }
        LinearLayout fields = fields();
        TextView feedback = feedback(fields);
        AlertDialog dialog = dialog("Numaram ve Telegram doğrulaması", fields, "Tekrar dene");
        Runnable lookup = () -> send(dialog, feedback, () -> PhoneDirectory.request("status"), response -> {
            boolean registered = response.getBoolean("registered");
            boolean visible = response.getBoolean("discoverable");
            dialog.dismiss();
            if (registered) {
                store(state.edit().putString(PhoneDirectory.VERIFIED_ORIGIN, origin));
                MessageService.sendQueued();
                onRegistered.run();
                showVisibility(visible);
            } else {
                if (PhoneDirectory.registered(state)) {
                    store(state.edit().remove(PhoneDirectory.VERIFIED_ORIGIN));
                    MessageService.sendQueued();
                }
                showRegistration();
            }
        });
        dialog.setOnShowListener(unused -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> lookup.run());
            lookup.run();
        });
        dialog.show();
    }

    private void showRegistration() {
        LinearLayout fields = fields();
        EditText phone = field(fields, "Kendi numaran · +90 5XX XXX XX XX", InputType.TYPE_CLASS_PHONE, 32);
        TextView feedback = feedback(fields);
        feedback.setText("Numaran Telegram’a kayıtlı olmalı. Kod isteyince bu numaraya Telegram doğrulama mesajı göndereceğiz.");
        AlertDialog dialog = dialog("Numaranı doğrula", fields, "Telegram’dan kod al");
        onSubmit(dialog, feedback, () -> {
            String number = parseNumber(phone);
            if (number == null) return;
            String origin = origin();
            send(dialog, feedback, () -> PhoneDirectory.start(number, state.getString("profile-name", "")), response -> {
                String challenge = response.getString("challenge");
                long expires = response.getLong("expires");
                if (!ChatContent.uuid(challenge) || expires <= System.currentTimeMillis()) {
                    throw new IOException("Kod isteği doğrulanamadı. Yeniden kod al.");
                }
                store(state.edit().putString(PENDING, challenge).putString(PENDING_ORIGIN, origin)
                        .putString(PENDING_NUMBER, number).putLong(PENDING_EXPIRES, expires));
                dialog.dismiss();
                showVerification(challenge, number);
            });
        });
    }

    private void showVerification(String challenge, String number) {
        LinearLayout fields = fields();
        EditText code = field(fields, "Telegram’daki 6 haneli kod", InputType.TYPE_CLASS_NUMBER, 6);
        CheckBox visible = discovery(fields, false);
        TextView feedback = feedback(fields);
        AlertDialog dialog = dialog("Telegram kodunu gir", fields, "Doğrula");
        dialog.setButton(AlertDialog.BUTTON_NEUTRAL, "Yeni kod", (d, w) -> showRegistration());
        onSubmit(dialog, feedback, () -> {
            String value = code.getText().toString().trim();
            if (!value.matches("[0-9]{6}")) {
                code.setError("Altı haneli kodu gir.");
                return;
            }
            boolean discoverable = visible.isChecked();
            String origin = origin();
            send(dialog, feedback, () -> PhoneDirectory.request("verify").put("challenge", challenge)
                    .put("code", value).put("discoverable", discoverable), response -> {
                if (!response.getBoolean("registered")) throw new IOException("Numara doğrulanamadı.");
                store(state.edit().putString(PhoneDirectory.VERIFIED_ORIGIN, origin).putString(PhoneDirectory.VERIFIED_NUMBER, number)
                        .remove(PENDING).remove(PENDING_NUMBER).remove(PENDING_ORIGIN).remove(PENDING_EXPIRES));
                MessageService.sendQueued();
                onRegistered.run();
                dialog.dismiss();
                showVisibility(response.getBoolean("discoverable"));
            });
        });
    }

    private void showVisibility(boolean discoverable) {
        LinearLayout fields = fields();
        TextView verified = feedback(fields);
        String number = origin().equals(state.getString(PhoneDirectory.VERIFIED_ORIGIN, ""))
                ? state.getString(PhoneDirectory.VERIFIED_NUMBER, "") : "";
        verified.setText(number.isEmpty() ? "Bu cihazın numarası doğrulandı." : "Doğrulanan numara " + number);
        CheckBox visible = discovery(fields, discoverable);
        TextView feedback = feedback(fields);
        AlertDialog dialog = dialog("Numaramla bulunma", fields, "Kaydet");
        dialog.setButton(AlertDialog.BUTTON_NEUTRAL, "Numarayı değiştir", (d, w) -> showRegistration());
        onSubmit(dialog, feedback, () -> {
            boolean enabled = visible.isChecked();
            send(dialog, feedback, () -> PhoneDirectory.request("visibility").put("discoverable", enabled), response -> {
                if (!response.getBoolean("registered") || response.getBoolean("discoverable") != enabled) {
                    throw new IOException("Görünürlük ayarı kaydedilemedi.");
                }
                dialog.dismiss();
            });
        });
    }

    private CheckBox discovery(LinearLayout container, boolean enabled) {
        CheckBox box = new CheckBox(activity);
        box.setText("Numaramı bilen doğrulanmış kişiler beni bulup mesaj gönderebilsin");
        box.setChecked(enabled);
        container.addView(box);
        return box;
    }

    private AlertDialog dialog(String title, View fields, String positive) {
        return new AlertDialog.Builder(activity).setTitle(title).setView(fields)
                .setNegativeButton("Kapat", null).setPositiveButton(positive, null).create();
    }

    private void onSubmit(AlertDialog dialog, TextView feedback, Runnable submit) {
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            submit.run();
        }));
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

    private boolean requireRelay() {
        if (InternetRelay.enabled(state)) return true;
        new AlertDialog.Builder(activity).setTitle("HTTPS aktarımını aç")
                .setMessage("Numara doğrulama ve kişi bulma için HTTPS’i aç.")
                .setPositiveButton("Tamam", null).show();
        return false;
    }

    private String origin() { return InternetRelay.origin(state); }

    private void send(AlertDialog dialog, TextView feedback, Request request, Success success) {
        if (!InternetRelay.enabled(state)) {
            feedback.setText("İnternet aktarımı kapalı. HTTPS’i açıp tekrar dene.");
            return;
        }
        String origin = origin();
        String access = state.getString(InternetRelay.ACCESS_KEY, "");
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
        feedback.setText("Bağlanılıyor…");
        ConnectivityManager network = activity.getSystemService(ConnectivityManager.class);
        new Thread(() -> {
            try {
                JSONObject response = InternetRelay.phone(network, origin, access, request.create());
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || activity.isDestroyed()) return;
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    if (!origin.equals(origin()) || !access.equals(state.getString(InternetRelay.ACCESS_KEY, ""))
                            || !InternetRelay.enabled(state)) {
                        feedback.setText("Aktarıcı ayarları değişti. Yeniden dene.");
                        return;
                    }
                    try {
                        success.accept(response);
                    } catch (IOException error) {
                        feedback.setText(error.getMessage());
                    } catch (JSONException | GeneralSecurityException | IllegalArgumentException error) {
                        feedback.setText("Aktarıcıdan gelen doğrulama bilgisi geçersiz.");
                    }
                });
            } catch (Exception error) {
                activity.runOnUiThread(() -> {
                    if (!dialog.isShowing() || activity.isDestroyed()) return;
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    feedback.setText(error instanceof PhoneDirectory.RequestException ? error.getMessage()
                            : InternetRelay.explain(error));
                });
            }
        }, "closecells-phone-directory").start();
    }

    private static void store(SharedPreferences.Editor editor) throws IOException {
        if (!editor.commit()) throw new IOException("Telefon ayarları kaydedilemedi.");
    }

    interface Request {
        JSONObject create() throws JSONException, GeneralSecurityException, IOException;
    }

    interface Success {
        void accept(JSONObject value) throws JSONException, GeneralSecurityException, IOException;
    }
}
