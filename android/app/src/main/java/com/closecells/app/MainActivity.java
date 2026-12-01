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
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.SocketException;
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

    private static final int OPEN_INVITATION = 41;
    private static final int ATTEMPTS = 5;
    private static final String ACCEPT_OUT = "accept.out.";
    private static final String ACCEPTED = "accept.confirmed.";
    private final Runnable sendAcceptances = this::transmitAcceptances;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final java.util.Map<String, Outgoing> drafts = new java.util.HashMap<>();
    private LocalTransport transport;
    private AlertDialog activeChat;
    private String activePerson;
    private TextView activeTranscript;

    private static final class Outgoing {
        final String text;
        final String frame;
        final MessageLink link;
        boolean delivered;

        Outgoing(String text, String frame, MessageLink link) {
            this.text = text;
            this.frame = frame;
            this.link = link;
        }
    }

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
        if (savedInstanceState == null) openSharedInvitation(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        openSharedInvitation(intent);
    }

    private void openSharedInvitation(Intent intent) {
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(intent.getAction())) {
            android.os.Parcelable stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) uri = (Uri) stream;
        }
        if (uri != null && "content".equals(uri.getScheme())) readInvitation(uri);
    }

    @Override
    protected void onStart() {
        super.onStart();
        try {
            transport = new LocalTransport((frame, source) ->
                    runOnUiThread(() -> receiveFrame(frame, source)));
            handler.post(sendAcceptances);
        } catch (SocketException error) {
            transport = null;
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        handler.removeCallbacks(sendAcceptances);
        if (transport != null) transport.close();
        transport = null;
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != OPEN_INVITATION || result != RESULT_OK || data == null || data.getData() == null) return;
        readInvitation(data.getData());
    }

    private void readInvitation(Uri uri) {
        new Thread(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException();
                String link = InvitationFiles.read(input);
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) reviewLink(link); });
            } catch (IOException | SecurityException error) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        notice("Davet açılamadı", "CloseCells davet dosyasını seç.");
                    }
                });
            }
        }, "CloseCells davet dosyası").start();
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
        new AlertDialog.Builder(this).setTitle("Davet")
                .setItems(new String[]{"Davet paylaş", "Davet dosyasını aç"}, (dialog, item) -> {
                    if (item == 0) withName(this::shareInvite);
                    else openInvitation();
                })
                .setNegativeButton("Kapat", null).show();
    }

    private void openInvitation() {
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("*/*");
        try {
            startActivityForResult(picker, OPEN_INVITATION);
        } catch (android.content.ActivityNotFoundException error) {
            notice("Dosya seçici bulunamadı", "CloseCells davet dosyasını açmak için bir dosya yöneticisi gerekli.");
        }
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
            shareInvitation(getInvite());
        } catch (GeneralSecurityException | IOException error) {
            notice("Davet oluşturulamadı", "Davet dosyası hazırlanamadı. Tekrar dene.");
        }
    }

    private void reviewLink(String rawLink) {
        try {
            PairingLink invite = PairingLink.read(rawLink, System.currentTimeMillis());
            if (invite.type != PairingLink.INVITE || invite.messageKey == null) {
                notice("Yeni davet gerekli", "Gönderenden CloseCells 0.07 ile davet oluşturmasını iste.");
                return;
            }
            if (invite.fingerprint.equals(PairingLink.fingerprint(identity().getPublic()))) {
                notice("Kendi davetin", "Bu daveti diğer telefonda aç.");
                return;
            }
            showInvitation(invite, rawLink);
        } catch (IOException error) {
            notice("Davet açılamadı", error.getMessage());
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            notice("Davet açılamadı", "Dosya geçersiz veya cihaz kimliğine ulaşılamadı.");
        }
    }

    private void showInvitation(PairingLink invite, String rawLink) {
        String savedName = state.getString(NAME, "");
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(invite.name)
                .setNegativeButton("Reddet", null);
        if (PairingLink.validName(savedName)) {
            builder.setPositiveButton("Kabul et",
                    (dialog, which) -> acceptInvite(invite, rawLink, savedName)).show();
            return;
        }
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Görünen adın");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        AlertDialog dialog = builder.setView(fieldBox(name)).setPositiveButton("Kabul et", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String entered = name.getText().toString().trim();
                    if (!PairingLink.validName(entered)) {
                        name.setError("Geçerli bir ad gir.");
                        return;
                    }
                    dialog.dismiss();
                    acceptInvite(invite, rawLink, entered);
                }));
        dialog.show();
    }

    private void acceptInvite(PairingLink invite, String rawLink, String name) {
        try {
            if (invite.expiresAt <= System.currentTimeMillis()) {
                notice("Davetin süresi doldu", "Gönderenden yeni bir davet iste.");
                return;
            }
            String response = PairingLink.respond(invite, name, identity(), messageKeys().getPublic());
            save(state.edit().putString(NAME, name).putString(ACCEPT_OUT + invite.nonce, rawLink + "\n" + response));
            notifyShort("Kabul gönderiliyor. İki telefonda da CloseCells açık kalsın.");
            handler.removeCallbacks(sendAcceptances);
            if (transport != null) handler.post(sendAcceptances);
        } catch (GeneralSecurityException | IOException error) {
            notice("Davet kabul edilemedi", "Davet kaydedilemedi. Tekrar dene.");
        }
    }

    private void transmitAcceptances() {
        LocalTransport network = transport;
        if (network == null) return;
        ArrayList<String> responses = new ArrayList<>();
        SharedPreferences.Editor expired = state.edit();
        long now = System.currentTimeMillis();
        state.getAll().forEach((key, value) -> {
            if (!key.startsWith(ACCEPT_OUT) || !(value instanceof String)) return;
            try {
                String stored = (String) value;
                String response = stored.substring(stored.indexOf('\n') + 1);
                PairingLink.read(response, now);
                responses.add(response);
            } catch (GeneralSecurityException | IOException | IllegalArgumentException error) {
                expired.remove(key);
            }
        });
        expired.apply();
        if (responses.isEmpty()) return;
        new Thread(() -> {
            for (String response : responses) {
                try {
                    network.broadcast(InviteReceipt.ACCEPT + response);
                } catch (IOException ignored) {
                    // Retry while the activity and invitation are active.
                }
            }
        }, "CloseCells davet kabulü").start();
        handler.postDelayed(sendAcceptances, 2200);
    }

    private void receiveAcceptance(String frame, InetSocketAddress source)
            throws GeneralSecurityException, IOException {
        long now = System.currentTimeMillis();
        PairingLink response = PairingLink.read(frame.substring(InviteReceipt.ACCEPT.length()), now);
        if (response.type != PairingLink.RESPONSE || response.messageKey == null
                || !response.target.equals(PairingLink.fingerprint(identity().getPublic()))) return;

        String acceptedKey = ACCEPTED + response.nonce;
        String marker = response.expiresAt + ":" + response.fingerprint;
        String prior = state.getString(acceptedKey, "");
        if (!prior.isEmpty()) {
            if (prior.equals(marker) && !contactName(response.fingerprint).isEmpty()) {
                acknowledgeInvitation(response, source);
            }
            return;
        }

        String pending = state.getString(PENDING, "");
        if (pending.isEmpty()) return;
        PairingLink invite = PairingLink.read(pending, now);
        if (!response.answers(invite)) return;

        SharedPreferences.Editor editor = saveContact(state.edit(), response)
                .putString(acceptedKey, marker).remove(PENDING);
        state.getAll().forEach((key, value) -> {
            if (!key.startsWith(ACCEPTED) || !(value instanceof String)) return;
            try {
                String expires = ((String) value).split(":", 2)[0];
                if (Long.parseLong(expires) <= now) editor.remove(key);
            } catch (NumberFormatException error) {
                editor.remove(key);
            }
        });
        save(editor);
        acknowledgeInvitation(response, source);
        revealPairedContact(response.fingerprint);
        notifyShort(response.name + " daveti kabul etti.");
    }

    private void acknowledgeInvitation(PairingLink response, InetSocketAddress source)
            throws GeneralSecurityException, IOException {
        String ack = InviteReceipt.create(response, identity().getPrivate());
        LocalTransport network = transport;
        new Thread(() -> {
            try {
                network.send(ack, source);
            } catch (IOException ignored) {
                // The recipient retransmits acceptance if needed.
            }
        }, "CloseCells davet onayı").start();
    }

    private void receiveInvitationAck(String frame) throws GeneralSecurityException, IOException {
        String[] fields = frame.split(":", 3);
        if (fields.length != 3 || fields[1].length() != 36) return;
        String key = ACCEPT_OUT + fields[1];
        String stored = state.getString(key, "");
        int separator = stored.indexOf('\n');
        if (separator < 0) return;
        long now = System.currentTimeMillis();
        PairingLink invite = PairingLink.read(stored.substring(0, separator), now);
        PairingLink response = PairingLink.read(stored.substring(separator + 1), now);
        if (!response.answers(invite) || !InviteReceipt.verifies(frame, response, invite.signingKey)) return;
        save(saveContact(state.edit(), invite).remove(key));
        revealPairedContact(invite.fingerprint);
        notifyShort(invite.name + " eklendi. Mesaj yazabilirsin.");
    }

    private void revealPairedContact(String person) {
        if (activeChat == null) showContactList();
        else updateChat(person);
    }

    private void notifyShort(String message) {
        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_SHORT).show();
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
                        drafts.remove(person);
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

    private void redrawTranscript(String person, TextView transcript) {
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
        ScrollView scroll = (ScrollView) transcript.getParent();
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void showChat(String person) {
        if (contactName(person).isEmpty()) return;
        if (activeChat != null) activeChat.dismiss();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        ScrollView scroll = new ScrollView(this);
        TextView transcript = text("", 15, TEXT);
        transcript.setTextIsSelectable(true);
        scroll.addView(transcript);
        box.addView(scroll, new LinearLayout.LayoutParams(-1, dp(165)));
        redrawTranscript(person, transcript);
        EditText composer = new EditText(this);
        composer.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        composer.setMaxLines(4);
        composer.setHint("Mesaj yaz");
        composer.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MessageLink.MAX_BYTES)});
        box.addView(composer, new LinearLayout.LayoutParams(-1, -2));
        TextView status = text("İki telefonda da CloseCells açık ve Wi-Fi ağı aynı olmalı.", 13, MUTED);
        box.addView(status);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(contactName(person)).setView(fieldBox(box))
                .setNegativeButton("Kapat", null).setNeutralButton("Kişiyi sil", (d, w) -> confirmDelete(person))
                .setPositiveButton("Gönder", null).create();
        activeChat = dialog;
        activePerson = person;
        activeTranscript = transcript;
        dialog.setOnDismissListener(unused -> {
            if (activeChat == dialog) {
                activeChat = null;
                activePerson = null;
                activeTranscript = null;
            }
        });
        dialog.setOnShowListener(unused -> {
            Button send = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            send.setOnClickListener(view -> sendChat(person, composer, status, send));
        });
        dialog.show();
    }

    private void sendChat(String person, EditText composer, TextView status, Button button) {
        if (transport == null) {
            status.setText("Wi-Fi bağlantısı açılamadı. Uygulamayı yeniden aç.");
            return;
        }
        if (!state.contains(ENCRYPTION + person)) {
            status.setText("Bu kişiyle yeni bir davet paylaş.");
            return;
        }
        String message = composer.getText().toString().trim();
        try {
            Outgoing pending = drafts.get(person);
            long now = System.currentTimeMillis();
            if (pending == null || !pending.text.equals(message) || pending.link.createdAt <= now - MessageLink.LIFETIME) {
                String frame = MessageLink.create(message, identity(), person,
                        contactKey(ENCRYPTION, person, "RSA"), now);
                pending = new Outgoing(message, frame, MessageLink.read(frame, now));
                drafts.put(person, pending);
            }
            button.setEnabled(false);
            status.setText("Gönderiliyor…");
            transmit(person, pending, composer, status, button, 0);
        } catch (IOException error) {
            composer.setError(error.getMessage());
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            status.setText("Mesaj hazırlanamadı. Gerekirse yeniden davet et.");
        }
    }

    private void transmit(String person, Outgoing pending, EditText composer, TextView status,
                          Button button, int attempt) {
        if (pending.delivered) {
            if (composer.getText().toString().trim().equals(pending.text)) composer.setText("");
            status.setText("Teslim edildi.");
            button.setEnabled(true);
            return;
        }
        LocalTransport network = transport;
        if (attempt >= ATTEMPTS || network == null || drafts.get(person) != pending) {
            status.setText("Teslim onayı gelmedi. Karşı telefonda CloseCells’i açıp yeniden gönder.");
            button.setEnabled(true);
            return;
        }
        new Thread(() -> {
            try {
                network.broadcast(pending.frame);
            } catch (IOException ignored) {
                // A brief interruption can recover on the next attempt.
            }
        }, "CloseCells mesaj").start();
        handler.postDelayed(() -> transmit(person, pending, composer, status, button, attempt + 1), 850);
    }

    private void receiveFrame(String frame, InetSocketAddress source) {
        if (transport == null) return;
        try {
            if (frame.startsWith(InviteReceipt.ACCEPT)) {
                receiveAcceptance(frame, source);
                return;
            }
            if (frame.startsWith(InviteReceipt.ACK)) {
                receiveInvitationAck(frame);
                return;
            }
            if (frame.startsWith(DeliveryReceipt.PREFIX)) {
                receiveReceipt(frame);
                return;
            }
            if (!frame.startsWith(MessageLink.PREFIX)) return;
            long now = System.currentTimeMillis();
            MessageLink link = MessageLink.read(frame, now);
            if (!link.recipient.equals(PairingLink.fingerprint(identity().getPublic()))
                    || contactName(link.sender).isEmpty() || !state.contains(SIGNING + link.sender)) return;
            String message = link.open(contactKey(SIGNING, link.sender, "EC"), messageKeys().getPrivate());
            if (!state.contains(SEEN + link.id)) {
                SharedPreferences.Editor editor = state.edit().putLong(SEEN + link.id, link.createdAt);
                state.getAll().forEach((key, value) -> {
                    if (key.startsWith(SEEN) && value instanceof Long && (Long) value <= now - MessageLink.LIFETIME) {
                        editor.remove(key);
                    }
                });
                save(addMessage(editor, link.sender, message, false));
                updateChat(link.sender);
            }
            String acknowledgement = DeliveryReceipt.create(link, identity().getPrivate());
            LocalTransport network = transport;
            new Thread(() -> {
                try {
                    network.send(acknowledgement, source);
                } catch (IOException ignored) {
                    // Sender retries the same message and gets a fresh receipt.
                }
            }, "CloseCells teslim onayı").start();
        } catch (IOException | GeneralSecurityException | JSONException | IllegalArgumentException ignored) {
            // Network traffic that cannot be authenticated or saved does not produce a receipt.
        }
    }

    private void receiveReceipt(String frame) throws GeneralSecurityException, IOException, JSONException {
        for (java.util.Map.Entry<String, Outgoing> item : drafts.entrySet()) {
            String person = item.getKey();
            Outgoing pending = item.getValue();
            if (!DeliveryReceipt.verifies(frame, pending.link, contactKey(SIGNING, person, "EC"))) continue;
            save(addMessage(state.edit(), person, pending.text, true));
            pending.delivered = true;
            drafts.remove(person);
            updateChat(person);
            return;
        }
    }

    private void updateChat(String person) {
        renderContacts();
        if (person.equals(activePerson) && activeTranscript != null) redrawTranscript(person, activeTranscript);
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

    private void shareInvitation(String link) throws IOException {
        Uri file = InvitationFiles.create(this, link, false);
        Intent share = new Intent(Intent.ACTION_SEND).setType(InvitationFiles.MIME)
                .putExtra(Intent.EXTRA_STREAM, file)
                .putExtra(Intent.EXTRA_TEXT, state.getString(NAME, ""))
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        share.setClipData(android.content.ClipData.newUri(getContentResolver(), "CloseCells", file));
        startActivity(Intent.createChooser(share, "Daveti paylaş"));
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
