package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;

public final class MainActivity extends Activity {
    private static final int FOREST = Color.rgb(16, 61, 53);
    private static final int MINT = Color.rgb(188, 235, 212);
    private static final int SURFACE = Color.rgb(248, 250, 247);
    private static final String KEY_ALIAS = "closecells.pairing.v1";
    private static final String CONTACT_PREFIX = "contact.";
    private static final String PENDING = "pending-invite";
    private static final String NAME = "profile-name";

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
        getWindow().setNavigationBarColor(FOREST);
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
            reviewLink(intent.getDataString());
        }
    }

    private void showHome() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(SURFACE);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(12), dp(6), dp(6), dp(6));
        bar.setBackgroundColor(FOREST);
        TextView title = text("CloseCells", 22, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setAutoSizeTextTypeUniformWithConfiguration(15, 22, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        bar.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        action(bar, "+", "Video ekle", () -> notice("Video ekle", "Bu testte davet akışı kullanılabilir."));
        action(bar, "▷", "Paylaşım videoları", () -> notice("Paylaşım videoları", "Video paylaşımı sonraki aşamada eklenecek."));
        action(bar, "▦", "İndirme barkodu", () -> notice("İndirme barkodu", "Kararlı sürüm yayımlandığında indirme QR kodu burada görünür."));
        Button menu = action(bar, "⋮", "Menü", null);
        menu.setOnClickListener(view -> showMenu(menu));
        root.addView(bar);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(12), dp(14), dp(8));
        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(16);
        search.setHint("Ara · Kişi veya grup");
        search.setText(query);
        body.addView(search, new LinearLayout.LayoutParams(-1, dp(48)));
        LinearLayout filters = new LinearLayout(this);
        ArrayList<Button> buttons = new ArrayList<>();
        for (String label : new String[]{"Tümü", "Kişiler", "Gruplar"}) {
            Button button = new Button(this);
            button.setAllCaps(false);
            button.setText(label);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setPadding(dp(8), 0, dp(8), 0);
            filters.addView(button, new LinearLayout.LayoutParams(0, dp(48), 1));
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
            button.setBackgroundTintList(ColorStateList.valueOf(selected ? MINT : Color.WHITE));
        }
    }

    private void renderContacts() {
        contacts.removeAllViews();
        ArrayList<String> names = new ArrayList<>();
        if (!filter.equals("Gruplar")) {
            state.getAll().forEach((key, value) -> {
                if (key.startsWith(CONTACT_PREFIX) && value instanceof String) {
                    String name = (String) value;
                    if (name.toLowerCase(turkish).contains(query.trim().toLowerCase(turkish))) {
                        names.add(name);
                    }
                }
            });
        }
        Collections.sort(names, java.text.Collator.getInstance(turkish));
        for (String name : names) {
            TextView row = text(name + "\nDavet ile eklendi", 17, FOREST);
            row.setPadding(dp(14), dp(12), dp(14), dp(12));
            GradientDrawable tile = new GradientDrawable();
            tile.setColor(Color.WHITE);
            tile.setCornerRadius(dp(13));
            row.setBackground(tile);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.bottomMargin = dp(6);
            contacts.addView(row, params);
        }
        if (names.isEmpty()) {
            String message = !query.isEmpty() ? "Eşleşen kişi veya grup yok."
                    : filter.equals("Gruplar") ? "Henüz grup yok."
                    : "Henüz kişi yok. ⋮ menüsünden davet bağlantısı oluşturabilirsin.";
            contacts.addView(text(message, 15, FOREST));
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
                .setItems(new String[]{"Davet oluştur veya paylaş", "Gelen bağlantıyı yapıştır"},
                        (dialog, item) -> {
                            if (item == 0) withName(this::shareInvite);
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
        field.setHint("closecells://davet/…");
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2048)});
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Gelen bağlantı")
                .setView(fieldBox(field)).setNegativeButton("Vazgeç", null)
                .setPositiveButton("Aç", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String link = field.getText().toString().trim();
                    if (!link.startsWith(PairingLink.PREFIX)) {
                        field.setError("CloseCells bağlantısının tamamını yapıştır.");
                        return;
                    }
                    dialog.dismiss();
                    reviewLink(link);
                }));
        dialog.show();
    }

    private void shareInvite() {
        try {
            String link = state.getString(PENDING, "");
            try {
                PairingLink.read(link, System.currentTimeMillis());
            } catch (GeneralSecurityException | IOException | IllegalArgumentException ignored) {
                link = PairingLink.newInvite(state.getString(NAME, ""), identity(), System.currentTimeMillis());
                save(state.edit().putString(PENDING, link));
            }
            shareDialog("Davet hazır", "Bu bağlantıyı eklemek istediğin kişiye gönder. "
                    + "Alıcıdan gelecek kabul bağlantısını CloseCells’te aç.", link);
        } catch (GeneralSecurityException | IOException error) {
            notice("Davet oluşturulamadı", "Davet kaydedilemedi. Tekrar dene.");
        }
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
            String response = PairingLink.respond(invite, state.getString(NAME, ""), identity());
            save(state.edit().putString(CONTACT_PREFIX + invite.fingerprint, invite.name));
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
            save(state.edit().putString(CONTACT_PREFIX + response.fingerprint, response.name).remove(PENDING));
            showContactList();
            notice("Kişi eklendi", response.name + " artık CloseCells listende.");
        } catch (IOException error) {
            notice("Kişi eklenemedi", "Telefonun depolama alanını kontrol et.");
        }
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

    private Button action(LinearLayout bar, String glyph, String label, Runnable onClick) {
        Button button = new Button(this, null, android.R.attr.borderlessButtonStyle);
        button.setText(glyph);
        button.setTextColor(Color.WHITE);
        button.setTextSize(22);
        button.setPadding(0, 0, 0, 0);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setContentDescription(label);
        bar.addView(button, new LinearLayout.LayoutParams(dp(44), dp(48)));
        if (onClick != null) button.setOnClickListener(view -> onClick.run());
        return button;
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
