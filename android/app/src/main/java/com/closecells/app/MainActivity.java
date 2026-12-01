package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.net.Uri;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int FOREST = Color.rgb(16, 61, 53);
    private static final int MINT = Color.rgb(188, 235, 212);
    private static final int SURFACE = Color.rgb(252, 250, 246);
    private static final int TEXT = Color.rgb(20, 43, 37);
    private static final int MUTED = Color.rgb(83, 105, 99);
    private static final int SEARCH_FILL = Color.rgb(240, 245, 241);
    private static final int FILTER_FILL = Color.rgb(237, 240, 236);
    private static final String KEY_ALIAS = "closecells.pairing.v1";
    private static final String CONTACT_PREFIX = "contact.";
    private static final String PENDING = "pending-invite";
    private static final String NAME = "profile-name";
    private static final String CHAT = "chat.";
    private static final String SIGNING = "signing.";
    private static final String ENCRYPTION = "encryption.";
    private static final String SEEN = "seen.";
    private static final String MESSAGE_ALIAS = "closecells.message.v1";

    private final Locale turkish = new Locale("tr", "TR");
    private SharedPreferences state;
    private KeyPair identity;
    private LinearLayout contacts;
    private String filter = "Tümü";
    private String query = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        state = getSharedPreferences("closecells", MODE_PRIVATE);
        getWindow().setStatusBarColor(FOREST);
        getWindow().setNavigationBarColor(SURFACE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        showHome();
        if (savedInstanceState == null) handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            openLink(intent.getDataString());
        }
    }

    private void showHome() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(SURFACE);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), dp(7), dp(8), dp(7));
        bar.setBackgroundColor(FOREST);
        TextView title = text("CloseCells", 22, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setAutoSizeTextTypeUniformWithConfiguration(15, 22, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        bar.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        action(bar, R.drawable.ic_video_add, "Video ekle", true,
                () -> notice("Video ekle", "Bu testte davet akışı kullanılabilir."));
        action(bar, R.drawable.ic_video_feed, "Paylaşım videoları", false,
                () -> notice("Paylaşım videoları", "Video paylaşımı sonraki aşamada eklenecek."));
        action(bar, R.drawable.ic_download_qr, "İndirme barkodu", false,
                () -> notice("İndirme barkodu", "Kararlı sürüm yayımlandığında indirme QR kodu burada görünür."));
        ImageButton menu = action(bar, R.drawable.ic_more, "Menü", false, null);
        menu.setOnClickListener(view -> showMenu(menu));
        root.addView(bar);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(12), dp(14), dp(8));
        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(13), 0, dp(12), 0);
        searchBox.setBackground(surface(SEARCH_FILL, 14));
        ImageView searchIcon = new ImageView(this);
        searchIcon.setImageResource(R.drawable.ic_search);
        searchIcon.setColorFilter(MUTED);
        searchIcon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        searchBox.addView(searchIcon, new LinearLayout.LayoutParams(dp(20), dp(20)));
        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(16);
        search.setTextColor(TEXT);
        search.setHintTextColor(MUTED);
        search.setHint("Ara · Kişi veya grup");
        search.setText(query);
        search.setPaddingRelative(dp(9), 0, 0, 0);
        search.setBackground(null);
        searchBox.addView(search, new LinearLayout.LayoutParams(0, -1, 1));
        searchBox.setOnClickListener(view -> {
            search.requestFocus();
            getSystemService(android.view.inputmethod.InputMethodManager.class)
                    .showSoftInput(search, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
        });
        body.addView(searchBox, new LinearLayout.LayoutParams(-1, dp(48)));
        LinearLayout filters = new LinearLayout(this);
        filters.setPadding(0, dp(10), 0, 0);
        ArrayList<Button> buttons = new ArrayList<>();
        for (String label : new String[]{"Tümü", "Kişiler", "Gruplar"}) {
            Button button = new Button(this);
            button.setAllCaps(false);
            button.setSingleLine(true);
            button.setText(label);
            button.setTextSize(13);
            button.setTextColor(TEXT);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setPadding(dp(12), 0, dp(12), 0);
            button.setStateListAnimator(null);
            LinearLayout.LayoutParams chip = new LinearLayout.LayoutParams(-2, dp(44));
            if (!buttons.isEmpty()) chip.setMarginStart(dp(7));
            filters.addView(button, chip);
            buttons.add(button);
            button.setOnClickListener(view -> {
                filter = label;
                tintFilters(buttons);
                renderContacts();
            });
        }
        tintFilters(buttons);
        body.addView(filters);
        root.addView(body);
        ScrollView list = new ScrollView(this);
        contacts = new LinearLayout(this);
        contacts.setOrientation(LinearLayout.VERTICAL);
        contacts.setPadding(dp(14), 0, dp(14), dp(12));
        list.addView(contacts);
        root.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s.toString();
                renderContacts();
            }
            @Override public void afterTextChanged(Editable text) {}
        });
        renderContacts();
    }

    private void tintFilters(ArrayList<Button> buttons) {
        for (Button button : buttons) {
            boolean selected = filter.contentEquals(button.getText());
            button.setSelected(selected);
            button.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            button.setBackground(ripple(selected ? MINT : FILTER_FILL, 22));
        }
    }

    private void renderContacts() {
        contacts.removeAllViews();
        ArrayList<String> people = new ArrayList<>();
        if (!filter.equals("Gruplar")) {
            state.getAll().forEach((key, value) -> {
                if (key.startsWith(CONTACT_PREFIX) && value instanceof String) {
                    String name = (String) value;
                    if (name.toLowerCase(turkish).contains(query.trim().toLowerCase(turkish))) {
                        people.add(key.substring(CONTACT_PREFIX.length()));
                    }
                }
            });
        }
        java.text.Collator collator = java.text.Collator.getInstance(turkish);
        Collections.sort(people, (a, b) -> collator.compare(contactName(a), contactName(b)));
        for (String person : people) {
            String name = contactName(person);
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(10), 0, dp(10));

            String initial = name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(turkish);
            TextView avatar = text(initial, 19, FOREST);
            avatar.setGravity(Gravity.CENTER);
            avatar.setTypeface(null, Typeface.BOLD);
            avatar.setBackground(surface(MINT, 13));
            avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(avatar, new LinearLayout.LayoutParams(dp(48), dp(48)));

            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setPaddingRelative(dp(12), 0, 0, 0);
            TextView nameLabel = text(name, 16, TEXT);
            nameLabel.setTypeface(null, Typeface.BOLD);
            labels.addView(nameLabel);
            JSONArray messages = history(person);
            JSONObject last = messages.optJSONObject(messages.length() - 1);
            TextView summary = text(last == null ? "Davet ile eklendi" : last.optString("text"), 13, MUTED);
            summary.setSingleLine(true);
            summary.setEllipsize(android.text.TextUtils.TruncateAt.END);
            labels.addView(summary);
            row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            row.setBackground(ripple(Color.TRANSPARENT, 12));
            row.setFocusable(true);
            row.setOnClickListener(view -> showChat(person));
            row.setOnLongClickListener(view -> { confirmDelete(person); return true; });
            contacts.addView(row, new LinearLayout.LayoutParams(-1, -2));

            View divider = new View(this);
            divider.setBackgroundColor(Color.rgb(229, 235, 229));
            contacts.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));
        }
        if (people.isEmpty()) {
            String message = !query.isEmpty() ? "Eşleşen kişi veya grup yok."
                    : filter.equals("Gruplar") ? "Henüz grup yok."
                    : "Henüz kişi yok. ⋮ menüsünden davet bağlantısı oluşturabilirsin.";
            TextView empty = text(message, 14, MUTED);
            empty.setPadding(dp(2), dp(12), dp(2), dp(8));
            contacts.addView(empty);
        }
    }

    private void showMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add("Davet bağlantısı").setOnMenuItemClickListener(item -> {
            showInviteMenu(); return true;
        });
        menu.getMenu().add("Yeni grup").setOnMenuItemClickListener(item -> {
            notice("Yeni grup", "Grup oluşturma sonraki aşamada eklenecek."); return true;
        });
        menu.getMenu().add("Ayarlar").setOnMenuItemClickListener(item -> {
            editName(() -> notice("Ayarlar", "Görünen ad kaydedildi.")); return true;
        });
        menu.show();
    }

    private void showInviteMenu() {
        new AlertDialog.Builder(this).setTitle("Davet bağlantısı")
                .setItems(new String[]{"Davet oluştur veya paylaş", "Telefon numarasına SMS daveti",
                                "Gelen bağlantıyı yapıştır"}, (dialog, item) -> {
                            if (item == 0) withName(this::shareInvite);
                            else if (item == 1) withName(this::inviteByNumber);
                            else pasteLink();
                        })
                .setNegativeButton("Kapat", null).show();
    }

    private void withName(Runnable action) {
        if (PairingLink.validName(state.getString(NAME, ""))) action.run();
        else editName(action);
    }

    private void editName(Runnable afterSave) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setHint("Örneğin Ömer");
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        field.setText(state.getString(NAME, ""));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Görünen ad")
                .setView(fieldBox(field)).setNegativeButton("Vazgeç", null)
                .setPositiveButton("Kaydet", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String name = field.getText().toString().trim();
                    if (!PairingLink.validName(name)) {
                        field.setError("Geçerli bir ad gir.");
                        return;
                    }
                    try {
                        save(state.edit().putString(NAME, name));
                        dialog.dismiss();
                        afterSave.run();
                    } catch (IOException error) {
                        notice("Ad kaydedilemedi", "Telefonun depolama alanını kontrol et.");
                    }
                }));
        dialog.show();
    }

    private void pasteLink() {
        EditText field = new EditText(this);
        field.setHint("Davet, kabul veya mesaj bağlantısı");
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2048)});
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Gelen bağlantı")
                .setView(fieldBox(field)).setNegativeButton("Vazgeç", null)
                .setPositiveButton("Aç", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String link = field.getText().toString().trim();
                    if (!link.startsWith(PairingLink.PREFIX) && !link.startsWith(MessageLink.PREFIX)) {
                        field.setError("CloseCells bağlantısının tamamını yapıştır.");
                        return;
                    }
                    dialog.dismiss();
                    openLink(link);
                }));
        dialog.show();
    }

    private String getInvite() throws GeneralSecurityException, IOException {
        long now = System.currentTimeMillis();
        String existing = state.getString(PENDING, "");
        try {
            if (PairingLink.read(existing, now).messageKey != null) return existing;
        } catch (GeneralSecurityException | IOException | IllegalArgumentException ignored) {
            // A missing or expired invite is replaced when a new one is requested.
        }
        String link = PairingLink.newInvite(state.getString(NAME, ""), identity(), now, messageKeys().getPublic());
        save(state.edit().putString(PENDING, link));
        return link;
    }

    private void shareInvite() {
        try {
            shareDialog("Davet hazır", "Alıcıdan gelecek kabul bağlantısını CloseCells’te aç.", getInvite());
        } catch (GeneralSecurityException | IOException error) {
            notice("Davet oluşturulamadı", "Davet kaydedilemedi. Tekrar dene.");
        }
    }

    private void inviteByNumber() {
        EditText field = new EditText(this);
        field.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        field.setHint("+90 5xx xxx xx xx");
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Telefon numarasına davet")
                .setMessage("Davet SMS olarak hazırlanır. Karşı tarafın daveti kabul etmesi gerekir.")
                .setView(fieldBox(field)).setNegativeButton("Vazgeç", null)
                .setPositiveButton("SMS hazırla", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String number = field.getText().toString().trim().replaceAll("[ ()-]", "");
                    if (!number.matches("\\+?[0-9]{7,15}")) {
                        field.setError("Geçerli bir telefon numarası gir.");
                        return;
                    }
                    try {
                        String link = getInvite();
                        Intent sms = new Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null));
                        sms.putExtra("sms_body", link);
                        startActivity(sms);
                        dialog.dismiss();
                    } catch (android.content.ActivityNotFoundException error) {
                        notice("SMS uygulaması bulunamadı", "Paylaş menüsünden daveti gönderebilirsin.");
                    } catch (GeneralSecurityException | IOException error) {
                        notice("Davet oluşturulamadı", "Tekrar dene.");
                    }
                }));
        dialog.show();
    }

    private void openLink(String link) {
        if (link.startsWith(MessageLink.PREFIX)) receiveMessage(link);
        else reviewLink(link);
    }

    private void reviewLink(String rawLink) {
        try {
            PairingLink link = PairingLink.read(rawLink, System.currentTimeMillis());
            if (link.fingerprint.equals(PairingLink.fingerprint(identity().getPublic()))) {
                notice("Kendi bağlantın", "Bağlantıyı diğer telefonda aç.");
                return;
            }
            if (link.type == PairingLink.INVITE) {
                new AlertDialog.Builder(this).setTitle(link.name + " seni davet etti")
                        .setMessage("Bağlantıyı beklediğin kişiden aldıysan daveti kabul et. "
                                + "Ardından kabul bağlantısını ona geri gönder.")
                        .setNegativeButton("Reddet", null)
                        .setPositiveButton("Daveti kabul et",
                                (dialog, which) -> withName(() -> acceptInvite(link))).show();
            } else {
                reviewResponse(link);
            }
        } catch (IOException error) {
            notice("Bağlantı açılamadı", error.getMessage());
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            notice("Bağlantı açılamadı", "Bağlantı geçersiz veya cihaz kimliğine ulaşılamadı.");
        }
    }

    private void acceptInvite(PairingLink invite) {
        try {
            if (invite.expiresAt <= System.currentTimeMillis()) {
                notice("Davetin süresi doldu", "Gönderenden yeni bir bağlantı iste.");
                return;
            }
            String response = PairingLink.respond(invite, state.getString(NAME, ""), identity(),
                    invite.messageKey == null ? null : messageKeys().getPublic());
            save(saveContact(state.edit(), invite));
            showContactList();
            shareDialog("Davet kabul edildi",
                    "İki tarafın da kişiyi görebilmesi için kabul bağlantısını gönderene geri yolla.", response);
        } catch (GeneralSecurityException | IOException error) {
            notice("Davet kabul edilemedi", "Davet kaydedilemedi. Tekrar dene.");
        }
    }

    private void reviewResponse(PairingLink response) throws GeneralSecurityException, IOException {
        String pending = state.getString(PENDING, "");
        if (pending.isEmpty()) {
            notice("Bekleyen davet yok", "Bu kabul bağlantısı daha önce kullanılmış olabilir.");
            return;
        }
        PairingLink invite = PairingLink.read(pending, System.currentTimeMillis());
        if (!response.answers(invite)) {
            notice("Davet eşleşmedi", "Bu kabul bağlantısı başka bir davete ait.");
            return;
        }
        new AlertDialog.Builder(this).setTitle(response.name + " daveti kabul etti")
                .setMessage("Beklediğin kişi buysa listene ekle.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Kişiyi ekle", (dialog, which) -> finishPairing(response, pending)).show();
    }

    private void finishPairing(PairingLink response, String pending) {
        if (response.expiresAt <= System.currentTimeMillis() || !pending.equals(state.getString(PENDING, ""))) {
            notice("Davet artık geçerli değil", "Gerekirse yeni bir davet oluştur.");
            return;
        }
        try {
            save(saveContact(state.edit(), response).remove(PENDING));
            showContactList();
            notice("Kişi eklendi", response.name + " artık CloseCells listende.");
        } catch (IOException error) {
            notice("Kişi eklenemedi", "Telefonun depolama alanını kontrol et.");
        }
    }

    private SharedPreferences.Editor saveContact(SharedPreferences.Editor editor, PairingLink link) {
        editor.putString(CONTACT_PREFIX + link.fingerprint, link.name);
        editor.putString(SIGNING + link.fingerprint, Base64.getEncoder().encodeToString(link.signingKey.getEncoded()));
        if (link.messageKey != null) {
            editor.putString(ENCRYPTION + link.fingerprint,
                    Base64.getEncoder().encodeToString(link.messageKey.getEncoded()));
        }
        return editor;
    }

    private String contactName(String person) {
        return state.getString(CONTACT_PREFIX + person, "");
    }

    private void confirmDelete(String person) {
        new AlertDialog.Builder(this).setTitle("Kişiyi sil")
                .setMessage(contactName(person) + " ve bu telefondaki sohbet geçmişi silinecek.")
                .setNegativeButton("Vazgeç", null).setPositiveButton("Sil", (dialog, which) -> {
                    try {
                        save(state.edit().remove(CONTACT_PREFIX + person).remove(SIGNING + person)
                                .remove(ENCRYPTION + person).remove(CHAT + person));
                        renderContacts();
                    } catch (IOException error) {
                        notice("Kişi silinemedi", "Telefonun depolama alanını kontrol et.");
                    }
                }).show();
    }

    private JSONArray history(String person) {
        try {
            return new JSONArray(state.getString(CHAT + person, "[]"));
        } catch (JSONException error) {
            return new JSONArray();
        }
    }

    private SharedPreferences.Editor addMessage(SharedPreferences.Editor editor, String person,
                                                String message, boolean outgoing) throws JSONException {
        JSONArray existing = history(person);
        JSONArray limited = new JSONArray();
        for (int i = Math.max(0, existing.length() - 49); i < existing.length(); i++) {
            limited.put(existing.get(i));
        }
        limited.put(new JSONObject().put("text", message).put("outgoing", outgoing));
        return editor.putString(CHAT + person, limited.toString());
    }

    private void showChat(String person) {
        if (contactName(person).isEmpty()) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        TextView transcript = text("", 15, TEXT);
        StringBuilder lines = new StringBuilder();
        JSONArray messages = history(person);
        for (int i = 0; i < messages.length(); i++) {
            JSONObject item = messages.optJSONObject(i);
            if (item == null) continue;
            if (lines.length() != 0) lines.append("\n\n");
            lines.append(item.optBoolean("outgoing") ? "Sen: " : contactName(person) + ": ")
                    .append(item.optString("text"));
        }
        transcript.setText(lines.length() == 0 ? "Henüz mesaj yok." : lines.toString());
        transcript.setTextIsSelectable(true);
        scroll.addView(transcript);
        box.addView(scroll, new LinearLayout.LayoutParams(-1, dp(165)));
        EditText composer = new EditText(this);
        composer.setHint("Kısa bir test mesajı yaz");
        composer.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MessageLink.MAX_BYTES)});
        box.addView(composer, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(contactName(person)).setView(fieldBox(box))
                .setNegativeButton("Kapat", null).setNeutralButton("Kişiyi sil", (d, w) -> confirmDelete(person))
                .setPositiveButton("Mesajı hazırla", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    if (!state.contains(ENCRYPTION + person)) {
                        notice("Yeni davet gerekli", "Bu kişiyle iki telefonda da 0.05 davetini tamamlayın.");
                        return;
                    }
                    String message = composer.getText().toString().trim();
                    try {
                        String link = MessageLink.create(message, identity(), person,
                                contactKey(ENCRYPTION, person, "RSA"), System.currentTimeMillis());
                        save(addMessage(state.edit(), person, message, true));
                        renderContacts();
                        dialog.dismiss();
                        shareDialog("Şifreli mesaj hazır", "Bağlantıyı paylaş. Alıcı CloseCells’te açtığında mesajı görür.", link);
                    } catch (IOException error) {
                        composer.setError(error.getMessage());
                    } catch (GeneralSecurityException | JSONException | IllegalArgumentException error) {
                        notice("Mesaj hazırlanamadı", "Kişi anahtarı doğrulanamadı. Gerekirse yeniden davet et.");
                    }
                }));
        dialog.show();
    }

    private void receiveMessage(String raw) {
        try {
            long now = System.currentTimeMillis();
            MessageLink link = MessageLink.read(raw, now);
            if (!link.recipient.equals(PairingLink.fingerprint(identity().getPublic()))) {
                throw new IOException("Bu mesaj başka bir telefona ait.");
            }
            if (contactName(link.sender).isEmpty() || !state.contains(SIGNING + link.sender)) {
                throw new IOException("Gönderen listende yok. Önce davet işlemini tamamla.");
            }
            if (state.contains(SEEN + link.id)) {
                showChat(link.sender);
                return;
            }
            String message = link.open(contactKey(SIGNING, link.sender, "EC"), messageKeys().getPrivate());
            SharedPreferences.Editor editor = state.edit().putLong(SEEN + link.id, link.createdAt);
            state.getAll().forEach((key, value) -> {
                if (key.startsWith(SEEN) && value instanceof Long && (Long) value <= now - MessageLink.LIFETIME) {
                    editor.remove(key);
                }
            });
            save(addMessage(editor, link.sender, message, false));
            renderContacts();
            showChat(link.sender);
        } catch (IOException error) {
            notice("Mesaj açılamadı", error.getMessage());
        } catch (GeneralSecurityException | JSONException | IllegalArgumentException error) {
            notice("Mesaj açılamadı", "Mesaj doğrulanamadı veya eksik kopyalandı.");
        }
    }

    private PublicKey contactKey(String prefix, String person, String algorithm) throws GeneralSecurityException {
        byte[] encoded = Base64.getDecoder().decode(state.getString(prefix + person, ""));
        return KeyFactory.getInstance(algorithm).generatePublic(new X509EncodedKeySpec(encoded));
    }

    private KeyPair messageKeys() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        KeyStore.Entry saved = store.getEntry(MESSAGE_ALIAS, null);
        if (saved instanceof KeyStore.PrivateKeyEntry) {
            KeyStore.PrivateKeyEntry key = (KeyStore.PrivateKeyEntry) saved;
            return new KeyPair(key.getCertificate().getPublicKey(), key.getPrivateKey());
        }
        KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore");
        generator.initialize(new KeyGenParameterSpec.Builder(MESSAGE_ALIAS, KeyProperties.PURPOSE_DECRYPT)
                .setKeySize(2048).setDigests(KeyProperties.DIGEST_SHA256)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP).build());
        return generator.generateKeyPair();
    }

    private void showContactList() {
        filter = "Tümü";
        query = "";
        showHome();
    }

    private void shareDialog(String title, String caption, String link) {
        TextView address = text(link, 13, FOREST);
        address.setTextIsSelectable(true);
        new AlertDialog.Builder(this).setTitle(title).setMessage(caption).setView(fieldBox(address))
                .setNegativeButton("Kapat", null)
                .setNeutralButton("Kopyala", (dialog, which) -> {
                    android.content.ClipboardManager clipboard = getSystemService(android.content.ClipboardManager.class);
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("CloseCells bağlantısı", link));
                })
                .setPositiveButton("Paylaş", (dialog, which) -> startActivity(Intent.createChooser(
                        new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link),
                        "CloseCells bağlantısını paylaş"))).show();
    }

    private KeyPair identity() throws GeneralSecurityException, IOException {
        if (identity != null) return identity;
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        KeyStore.Entry existing = store.getEntry(KEY_ALIAS, null);
        if (existing instanceof KeyStore.PrivateKeyEntry) {
            KeyStore.PrivateKeyEntry entry = (KeyStore.PrivateKeyEntry) existing;
            identity = new KeyPair(entry.getCertificate().getPublicKey(), entry.getPrivateKey());
        } else {
            KeyPairGenerator generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256).build());
            identity = generator.generateKeyPair();
        }
        return identity;
    }

    private void save(SharedPreferences.Editor editor) throws IOException {
        if (!editor.commit()) throw new IOException("Cihaza kayıt yapılamadı.");
    }

    private ImageButton action(LinearLayout bar, int icon, String label, boolean highlighted,
                               Runnable onClick) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        button.setColorFilter(highlighted ? FOREST : Color.WHITE);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setBackground(ripple(highlighted ? MINT : Color.TRANSPARENT, 12));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(44), dp(44));
        size.setMarginStart(dp(1));
        bar.addView(button, size);
        if (onClick != null) button.setOnClickListener(view -> onClick.run());
        return button;
    }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(radius));
        return drawable;
    }

    private RippleDrawable ripple(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x300A6754),
                surface(color, radius), surface(Color.WHITE, radius));
    }

    private LinearLayout fieldBox(View field) {
        LinearLayout box = new LinearLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), dp(8));
        box.addView(field, new LinearLayout.LayoutParams(-1, -2));
        return box;
    }

    private TextView text(String label, int size, int color) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    private void notice(String title, String message) {
        new AlertDialog.Builder(this).setTitle(title).setMessage(message)
                .setPositiveButton("Tamam", null).show();
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
