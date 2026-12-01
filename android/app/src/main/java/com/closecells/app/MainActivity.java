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
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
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
    private static final String CONTACT_PREFIX = "contact.";
    private static final String PENDING = "pending-invite";
    private static final String NAME = "profile-name";
    private static final String SIGNING = "signing.";
    private static final String ENCRYPTION = "encryption.";

    private static final int OPEN_INVITATION = 41;
    private static final String ACCEPT_OUT = "accept.out.";
    private static final String REMOTE_OUT = "accept.remote.";
    private static final String ACCEPTED = "accept.confirmed.";
    private final Runnable sendAcceptances = this::transmitAcceptances;
    private final android.os.Handler handler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean resumed;
    private static final int PICK_ATTACHMENT = 52;
    private String activePerson;
    private LinearLayout activeTranscript;
    private TextView chatRelayStatus;
    private TextView relaySettingsStatus;
    private final SharedPreferences.OnSharedPreferenceChangeListener relayStatusListener = (prefs, key) -> {
        if (InternetRelay.URL_KEY.equals(key) || InternetRelay.ACCESS_KEY.equals(key)
                || InternetRelay.LAST_SUCCESS_KEY.equals(key) || InternetRelay.ERROR_KEY.equals(key)) {
            updateRelayStatus();
        }
    };

    private final Locale turkish = new Locale("tr", "TR");
    private SharedPreferences state;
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
        if (savedInstanceState == null) handleLaunch(getIntent());
        else {
            String restored = savedInstanceState.getString("open-chat");
            if (restored != null) showChat(restored);
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleLaunch(intent);
    }

    private void handleLaunch(Intent intent) {
        if (MessageService.OPEN_CHAT.equals(intent.getAction())) {
            String person = intent.getStringExtra(MessageService.PERSON);
            if (person != null && !contactName(person).isEmpty()) showChat(person);
            return;
        }
        Uri uri = null;
        if (Intent.ACTION_VIEW.equals(intent.getAction())) {
            uri = intent.getData();
        } else if (Intent.ACTION_SEND.equals(intent.getAction())) {
            android.os.Parcelable stream = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (stream instanceof Uri) uri = (Uri) stream;
        }
        if (uri == null && intent.getClipData() != null && intent.getClipData().getItemCount() == 1) {
            uri = intent.getClipData().getItemAt(0).getUri();
        }
        if (uri != null && "content".equals(uri.getScheme())) readInvitation(uri);
    }

    private final MessageService.Observer localMessages = new MessageService.Observer() {
        @Override public void ready() {
            handler.removeCallbacks(sendAcceptances);
            handler.post(sendAcceptances);
        }

        @Override public void control(String frame, InetSocketAddress source) {
            receiveFrame(frame, source);
        }

        @Override public void messageArrived(String person) {
            updateChat(person);
        }

        @Override public boolean isChatVisible(String person) {
            android.os.PowerManager power = getSystemService(android.os.PowerManager.class);
            android.app.KeyguardManager keyguard = getSystemService(android.app.KeyguardManager.class);
            return resumed && person.equals(activePerson) && power.isInteractive() && !keyguard.isKeyguardLocked();
        }
    };

    @Override
    protected void onStart() {
        super.onStart();
        state.registerOnSharedPreferenceChangeListener(relayStatusListener);
        updateRelayStatus();
        MessageService.attach(localMessages);
        startForegroundService(new Intent(this, MessageService.class));
        renderContacts();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (activePerson != null && localMessages.isChatVisible(activePerson)) {
            MessageService.markRead(state, activePerson);
            updateChat(activePerson);
        }
        if (android.os.Build.VERSION.SDK_INT >= 33 && Intent.ACTION_MAIN.equals(getIntent().getAction())
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                   != android.content.pm.PackageManager.PERMISSION_GRANTED
                && !state.getBoolean("notification-permission-asked", false)) {
            state.edit().putBoolean("notification-permission-asked", true).apply();
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 81);
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putString("open-chat", activePerson);
        super.onSaveInstanceState(state);
    }

    @Override
    public void onBackPressed() {
        if (activePerson == null) {
            super.onBackPressed();
        } else {
            exitChat();
        }
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == 81) MessageService.refreshBadge();
    }

    @Override
    protected void onStop() {
        super.onStop();
        state.unregisterOnSharedPreferenceChangeListener(relayStatusListener);
        handler.removeCallbacks(sendAcceptances);
        MessageService.detach(localMessages);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_RELAY_SETTINGS) {
            if (result == RESULT_OK && data != null && data.getData() != null) importRelaySettings(data.getData());
            return;
        }
        if (request == PICK_ATTACHMENT && result == RESULT_OK) {
            notice("Ek seçildi", "Bu test sürümünde ekler henüz gönderilemiyor.");
            return;
        }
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
        activePerson = null;
        activeTranscript = null;
        chatRelayStatus = null;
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
            JSONArray messages = ChatHistory.read(state, person);
            JSONObject last = messages.optJSONObject(messages.length() - 1);
            TextView summary = text(last == null ? "Davet ile eklendi" : last.optString("text"), 13, MUTED);
            summary.setSingleLine(true);
            summary.setEllipsize(android.text.TextUtils.TruncateAt.END);
            labels.addView(summary);
            row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            int unread = MessageService.unread(state, person);
            if (unread > 0) {
                TextView badge = text(Integer.toString(unread), 12, Color.WHITE);
                badge.setTypeface(null, Typeface.BOLD);
                badge.setGravity(Gravity.CENTER);
                badge.setMinWidth(dp(26));
                badge.setPadding(dp(6), 0, dp(6), 0);
                badge.setBackground(surface(FOREST, 14));
                badge.setContentDescription(unread + " okunmamış mesaj");
                row.addView(badge, new LinearLayout.LayoutParams(-2, dp(26)));
            }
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
        menu.getMenu().add("Davet ve eşleştirme").setOnMenuItemClickListener(item -> {
            showInviteMenu(); return true;
        });
        menu.getMenu().add("Yeni grup").setOnMenuItemClickListener(item -> {
            notice("Yeni grup", "Grup oluşturma sonraki aşamada eklenecek."); return true;
        });
        menu.getMenu().add("Ayarlar").setOnMenuItemClickListener(item -> {
            new AlertDialog.Builder(this).setTitle("Ayarlar")
                    .setItems(new String[]{"Görünen ad", "İnternet aktarımı"}, (dialog, choice) -> {
                        if (choice == 0) editName(() -> notice("Ayarlar", "Görünen ad kaydedildi."));
                        else editRelay();
                    }).show();
            return true;
        });
        menu.show();
    }

    private static final int PICK_RELAY_SETTINGS = 108;

    private String relayStatus(boolean settings) {
        if (state.getString(InternetRelay.ACCESS_KEY, "").isEmpty()) {
            return settings ? "İki telefonda da aynı ayar dosyasını aç." : "İnternet aktarımını kur";
        }
        String error = state.getString(InternetRelay.ERROR_KEY, "");
        if (!error.isEmpty()) return error;
        long last = state.getLong(InternetRelay.LAST_SUCCESS_KEY, 0);
        if (last == 0) return "Ayarlar kaydedildi. İnternet bağlantısı sınanıyor…";
        if (settings) return "Aktarıcı bağlı · "
                + android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(last));
        return "İnternet aktarımı bağlı";
    }

    private void updateRelayStatus() {
        if (chatRelayStatus != null) chatRelayStatus.setText(relayStatus(false));
        if (relaySettingsStatus != null) relaySettingsStatus.setText(relayStatus(true));
    }

    private void editRelay() {
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(18), dp(7), dp(18), dp(4));
        TextView status = text(relayStatus(true), 14, MUTED);
        fields.addView(status);
        Button open = new Button(this);
        open.setText("Ayar dosyasını aç");
        open.setAllCaps(false);
        fields.addView(open, new LinearLayout.LayoutParams(-1, -2));
        Button share = new Button(this);
        share.setText("Kayıtlı ayarları paylaş");
        share.setAllCaps(false);
        fields.addView(share, new LinearLayout.LayoutParams(-1, -2));
        share.setOnClickListener(view -> shareRelaySettings());

        EditText address = new EditText(this);
        address.setSingleLine(true);
        address.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        address.setHint("HTTPS servis adresi");
        address.setText(state.getString(InternetRelay.URL_KEY, InternetRelay.DEFAULT_ORIGIN));
        fields.addView(address, new LinearLayout.LayoutParams(-1, -2));

        EditText access = new EditText(this);
        access.setSingleLine(true);
        access.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        access.setHint("Aile erişim anahtarı");
        access.setText(state.getString(InternetRelay.ACCESS_KEY, ""));
        fields.addView(access, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("İnternet aktarımı")
                .setView(scroll).setNegativeButton("Kapat", null)
                .setNeutralButton("Devre dışı bırak", (d, w) -> {
                    state.edit().remove(InternetRelay.URL_KEY).remove(InternetRelay.ACCESS_KEY)
                            .remove(InternetRelay.LAST_SUCCESS_KEY).remove(InternetRelay.ERROR_KEY).apply();
                    MessageService.requestRelay();
                })
                .setPositiveButton("Kaydet ve bağlan", null).create();
        relaySettingsStatus = status;
        dialog.setOnDismissListener(unused -> {
            if (relaySettingsStatus == status) relaySettingsStatus = null;
        });
        open.setOnClickListener(view -> {
            Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("*/*");
            try {
                startActivityForResult(picker, PICK_RELAY_SETTINGS);
                dialog.dismiss();
            } catch (android.content.ActivityNotFoundException unavailable) {
                status.setText("Dosya seçici bulunamadı. Ayarları elle girebilirsin.");
            }
        });
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(view -> {
                    String origin;
                    try { origin = InternetRelay.normalizedUrl(address.getText().toString().trim()); }
                    catch (IOException invalid) { address.setError("Geçerli bir HTTPS servis adresi gir."); return; }
                    String token = access.getText().toString().trim();
                    if (!RelaySettings.validAccessKey(token)) {
                        access.setError("Geçerli aile erişim anahtarını gir.");
                        return;
                    }
                    saveRelaySettings(origin, token);
                    updateRelayStatus();
                }));
        dialog.show();
    }

    private void saveRelaySettings(String origin, String token) {
        state.edit().putString(InternetRelay.URL_KEY, origin).putString(InternetRelay.ACCESS_KEY, token)
                .remove(InternetRelay.LAST_SUCCESS_KEY)
                .remove(InternetRelay.ERROR_KEY).apply();
        MessageService.requestRelay();
    }

    private void importRelaySettings(Uri file) {
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(file)) {
                if (in == null) throw new IOException("CloseCells internet ayar dosyasını seç.");
                RelaySettings settings = RelaySettings.read(in);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    new AlertDialog.Builder(this).setTitle("Bu aktarıcıyı kullan")
                            .setMessage(settings.origin + "\n\nBu adresi tanıyorsan ayarları onayla.")
                            .setNegativeButton("Vazgeç", null)
                            .setPositiveButton("Kullan", (dialog, which) -> {
                                saveRelaySettings(settings.origin, settings.accessKey);
                                editRelay();
                            }).show();
                });
            } catch (IOException | SecurityException unavailable) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) notice("Ayar dosyası açılamadı",
                            "CloseCells internet ayar dosyasını seç. Dosyada HTTPS adresi ve aile anahtarı bulunmalı.");
                });
            }
        }, "CloseCells ayar dosyası").start();
    }

    private void shareRelaySettings() {
        final RelaySettings settings;
        try {
            settings = new RelaySettings(state.getString(InternetRelay.URL_KEY, ""),
                    state.getString(InternetRelay.ACCESS_KEY, ""));
        } catch (IOException missing) {
            notice("İnternet ayarı gerekiyor", "Önce HTTPS adresini ve aile anahtarını kaydet.");
            return;
        }
        new AlertDialog.Builder(this).setTitle("İnternet ayarlarını paylaş")
                .setMessage(settings.origin + "\n\nDosya aile erişim anahtarını içerir. Yalnızca güvendiğin aile üyesiyle paylaş.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Dosyayı paylaş", (dialog, which) -> {
                    try {
                        shareFile(InvitationFiles.createSettings(this, settings), "text/plain", "İnternet ayarlarını paylaş");
                    } catch (IOException error) {
                        notice("Ayarlar paylaşılamadı", "Dosyayı hazırlamak için tekrar dene.");
                    }
                }).show();
    }

    private void showInviteMenu() {
        new AlertDialog.Builder(this).setTitle("Davet")
                .setItems(new String[]{"Davet paylaş", "Davet, kabul veya onay dosyası aç", "Cihaz doğrulama kodum"}, (dialog, item) -> {
                    if (item == 0) withName(this::shareInvite);
                    else if (item == 1) openInvitation();
                    else showDeviceCode();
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
        String link = PairingLink.newInvite(state.getString(NAME, ""), DeviceKeys.identity(), now, DeviceKeys.messageKeys().getPublic());
        save(state.edit().putString(PENDING, link));
        return link;
    }

    private void shareInvite() {
        try {
            shareInvitation(getInvite(), "CloseCells-Davet.closecells", "Daveti paylaş");
        } catch (GeneralSecurityException | IOException error) {
            notice("Davet oluşturulamadı", "Davet dosyası hazırlanamadı. Tekrar dene.");
        }
    }

    private void reviewLink(String rawLink) {
        try {
            if (rawLink.startsWith(InviteReceipt.ACK)) {
                if (!completeInvitationAck(rawLink, null, REMOTE_OUT)) {
                    notice("Onay eşleşmedi", "Gönderdiğin kabul dosyasına karşılık gelen onayı aç.");
                }
                return;
            }
            PairingLink invite = PairingLink.read(rawLink, System.currentTimeMillis());
            if (invite.messageKey == null) {
                notice("Yeni davet gerekli", "Gönderenden güncel CloseCells ile yeniden davet paylaşmasını iste.");
                return;
            }
            if (invite.fingerprint.equals(PairingLink.fingerprint(DeviceKeys.identity().getPublic()))) {
                notice("Kendi dosyan", "Bu dosyayı diğer telefonda aç.");
                return;
            }
            if (invite.type == PairingLink.RESPONSE) showRemoteResponse(invite);
            else showInvitation(invite, rawLink);
        } catch (IOException error) {
            notice("Davet açılamadı", error.getMessage());
        } catch (GeneralSecurityException | IllegalArgumentException error) {
            notice("Davet açılamadı", "Dosya geçersiz veya cihaz kimliğine ulaşılamadı.");
        }
    }

    private String verificationCode(String fingerprint) {
        return fingerprint.substring(0, 4) + "-" + fingerprint.substring(4, 8) + "-" + fingerprint.substring(8, 12);
    }

    private void showDeviceCode() {
        try {
            notice("Cihaz doğrulama kodun", verificationCode(PairingLink.fingerprint(DeviceKeys.identity().getPublic())));
        } catch (IOException | GeneralSecurityException error) {
            notice("Cihaz kodu açılamadı", "Tekrar dene.");
        }
    }

    private void showInvitation(PairingLink invite, String rawLink) {
        new AlertDialog.Builder(this).setTitle(invite.name)
                .setMessage("Cihaz kodu " + verificationCode(invite.fingerprint)
                        + "\nBu kodu gönderen kişiyle doğrula.")
                .setNegativeButton("Reddet", null)
                .setNeutralButton("Aynı Wi-Fi", (dialog, which) -> withName(() -> acceptInvite(invite, rawLink, false)))
                .setPositiveButton("Uzaktan kabul", (dialog, which) -> withName(() -> acceptInvite(invite, rawLink, true)))
                .show();
    }

    private void acceptInvite(PairingLink invite, String rawLink, boolean remote) {
        try {
            if (invite.expiresAt <= System.currentTimeMillis()) {
                notice("Davetin süresi doldu", "Gönderenden yeni bir davet iste.");
                return;
            }
            String response = PairingLink.respond(invite, state.getString(NAME, ""),
                    DeviceKeys.identity(), DeviceKeys.messageKeys().getPublic());
            String prefix = remote ? REMOTE_OUT : ACCEPT_OUT;
            save(state.edit().putString(prefix + invite.nonce, rawLink + "\n" + response));
            if (remote) {
                shareInvitation(response, "CloseCells-Kabul.closecells", "Kabul dosyasını davet sahibine gönder");
                return;
            }
            notifyShort("Kabul gönderiliyor. İki telefonda da CloseCells açık kalsın.");
            handler.removeCallbacks(sendAcceptances);
            if (MessageService.transport() != null) handler.post(sendAcceptances);
        } catch (GeneralSecurityException | IOException error) {
            notice("Davet kabul edilemedi", "Davet kaydedilemedi. Tekrar dene.");
        }
    }

    private void showRemoteResponse(PairingLink response) throws GeneralSecurityException, IOException {
        if (!expectedRemoteResponse(response, System.currentTimeMillis())) {
            notice("Kabul eşleşmedi", "Bu kabul dosyası için geçerli davetin bulunamadı. Yeni davet paylaş.");
            return;
        }
        new AlertDialog.Builder(this).setTitle(response.name)
                .setMessage("Cihaz kodu " + verificationCode(response.fingerprint)
                        + "\nKodu aile üyenle doğrulayıp onay dosyasını ona gönder.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Onayla ve paylaş", (dialog, which) -> confirmRemoteResponse(response))
                .show();
    }

    private boolean expectedRemoteResponse(PairingLink response, long now)
            throws GeneralSecurityException, IOException {
        if (response.expiresAt <= now || !response.target.equals(PairingLink.fingerprint(DeviceKeys.identity().getPublic()))) {
            return false;
        }
        String prior = state.getString(ACCEPTED + response.nonce, "");
        if (!prior.isEmpty()) return prior.equals(acceptedMarker(response)) && !contactName(response.fingerprint).isEmpty();
        String pending = state.getString(PENDING, "");
        return !pending.isEmpty() && response.answers(PairingLink.read(pending, now));
    }

    private void confirmRemoteResponse(PairingLink response) {
        try {
            long now = System.currentTimeMillis();
            if (!expectedRemoteResponse(response, now)) {
                notice("Kabul eşleşmedi", "Yeni bir davet paylaş.");
                return;
            }
            String ack = InviteReceipt.create(response, DeviceKeys.identity().getPrivate());
            if (state.getString(ACCEPTED + response.nonce, "").isEmpty()) {
                recordAcceptedResponse(response, now);
                revealPairedContact(response.fingerprint);
            }
            shareInvitation(ack, "CloseCells-Onay.closecells", "Onay dosyasını aile üyene gönder");
        } catch (IOException | GeneralSecurityException | IllegalArgumentException error) {
            notice("Onay hazırlanamadı", "Kabul dosyasını yeniden açıp tekrar dene.");
        }
    }

    private void transmitAcceptances() {
        LocalTransport network = MessageService.transport();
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
                || !response.target.equals(PairingLink.fingerprint(DeviceKeys.identity().getPublic()))) return;

        String prior = state.getString(ACCEPTED + response.nonce, "");
        if (!prior.isEmpty()) {
            if (prior.equals(acceptedMarker(response)) && !contactName(response.fingerprint).isEmpty()) {
                acknowledgeInvitation(response, source);
            }
            return;
        }

        String pending = state.getString(PENDING, "");
        if (pending.isEmpty()) return;
        PairingLink invite = PairingLink.read(pending, now);
        if (!response.answers(invite)) return;

        recordAcceptedResponse(response, now);
        MessageService.rememberPeer(state, response.fingerprint, source);
        acknowledgeInvitation(response, source);
        revealPairedContact(response.fingerprint);
        notifyShort(response.name + " daveti kabul etti.");
    }

    private String acceptedMarker(PairingLink response) {
        return response.expiresAt + ":" + response.fingerprint;
    }

    private void recordAcceptedResponse(PairingLink response, long now) throws IOException {
        SharedPreferences.Editor editor = saveContact(state.edit(), response)
                .putString(ACCEPTED + response.nonce, acceptedMarker(response)).remove(PENDING);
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
    }

    private void acknowledgeInvitation(PairingLink response, InetSocketAddress source)
            throws GeneralSecurityException, IOException {
        String ack = InviteReceipt.create(response, DeviceKeys.identity().getPrivate());
        LocalTransport network = MessageService.transport();
        new Thread(() -> {
            try {
                network.send(ack, source);
            } catch (IOException ignored) {
                // The recipient retransmits acceptance if needed.
            }
        }, "CloseCells davet onayı").start();
    }

    private void receiveInvitationAck(String frame, InetSocketAddress source) throws GeneralSecurityException, IOException {
        completeInvitationAck(frame, source, ACCEPT_OUT);
    }

    private boolean completeInvitationAck(String frame, InetSocketAddress source, String prefix)
            throws GeneralSecurityException, IOException {
        String[] fields = frame.split(":", 3);
        if (fields.length != 3 || fields[1].length() != 36) return false;
        String key = prefix + fields[1];
        String stored = state.getString(key, "");
        int separator = stored.indexOf('\n');
        if (separator < 0) return false;
        long now = System.currentTimeMillis();
        PairingLink invite = PairingLink.read(stored.substring(0, separator), now);
        PairingLink response = PairingLink.read(stored.substring(separator + 1), now);
        if (!response.answers(invite) || !InviteReceipt.verifies(frame, response, invite.signingKey)) return false;
        save(saveContact(state.edit(), invite).remove(key));
        MessageService.rememberPeer(state, invite.fingerprint, source);
        revealPairedContact(invite.fingerprint);
        notifyShort(invite.name + " eklendi. Mesaj yazabilirsin.");
        return true;
    }

    private void revealPairedContact(String person) {
        if (activePerson == null) showContactList();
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
                                .remove(ENCRYPTION + person).remove(ChatHistory.PREFIX + person));
                        state.edit().remove(MessageService.PEER + person).apply();
                        MessageService.markRead(state, person);
                        if (person.equals(activePerson)) exitChat();
                        else renderContacts();
                    } catch (IOException error) {
                        notice("Kişi silinemedi", "Telefonun depolama alanını kontrol et.");
                    }
                }).show();
    }

    private void redrawTranscript(String person, LinearLayout transcript) {
        transcript.removeAllViews();
        JSONArray messages = ChatHistory.read(state, person);
        java.text.DateFormat formatter = new java.text.SimpleDateFormat("d MMM yyyy · HH:mm", turkish);
        if (messages.length() == 0) {
            transcript.addView(text("Henüz mesaj yok.", 15, MUTED));
        }
        for (int i = 0; i < messages.length(); i++) {
            JSONObject item = messages.optJSONObject(i);
            if (item == null) continue;
            boolean outgoing = item.optBoolean("outgoing");
            LinearLayout bubble = new LinearLayout(this);
            bubble.setOrientation(LinearLayout.VERTICAL);
            bubble.setPadding(dp(11), dp(7), dp(11), dp(7));
            bubble.setBackground(ripple(outgoing ? MINT : Color.rgb(227, 237, 249), 14));
            TextView body = text((outgoing ? "↑↑ " : "↓ ") + item.optString("text"), 16, TEXT);
            body.setMaxWidth(Math.min(dp(320), getResources().getDisplayMetrics().widthPixels * 7 / 10));
            bubble.addView(body);
            long time = item.optLong("time");
            String detail = time > 0 ? formatter.format(new java.util.Date(time)) : "";
            if (outgoing && time > 0) {
                String id = item.optString("id");
                String delivery = item.optBoolean("delivered") ? "Teslim edildi"
                        : state.contains(MessageService.OUTBOX + id) ? "Bekliyor" : "Teslim edilmedi";
                detail += " · " + delivery;
            }
            if (!detail.isEmpty()) bubble.addView(text(detail, 11, MUTED));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-2, -2);
            params.gravity = outgoing ? Gravity.END : Gravity.START;
            params.bottomMargin = dp(7);
            transcript.addView(bubble, params);
            int index = i;
            bubble.setFocusable(true);
            bubble.setOnLongClickListener(view -> {
                confirmDeleteMessage(person, item, index);
                return true;
            });
        }
        ScrollView scroll = (ScrollView) transcript.getParent();
        scroll.post(() -> scroll.scrollTo(0, transcript.getHeight()));
    }

    private void confirmDeleteMessage(String person, JSONObject item, int index) {
        new AlertDialog.Builder(this).setTitle("Mesajı sil")
                .setMessage("Mesaj bu telefondaki sohbetten silinecek.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Sil", (dialog, which) -> {
                    if (ChatHistory.remove(state, person, item, index)) updateChat(person);
                    else notice("Mesaj silinemedi", "Telefonun depolama alanını kontrol et.");
                }).show();
    }

    private void showChat(String person) {
        if (contactName(person).isEmpty()) return;
        activePerson = person;
        if (localMessages.isChatVisible(person)) MessageService.markRead(state, person);
        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);
        main.setBackgroundColor(SURFACE);
        main.addView(chatHeader(person), new LinearLayout.LayoutParams(-1, dp(62)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(14), dp(14), dp(14), dp(8));
        LinearLayout transcript = new LinearLayout(this);
        transcript.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(transcript, new ScrollView.LayoutParams(-1, -2));
        main.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.setPadding(dp(10), dp(5), dp(10), dp(9));
        bottom.setBackgroundColor(Color.WHITE);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.BOTTOM);
        row.setBackground(surface(SEARCH_FILL, 20));
        row.setPadding(dp(3), dp(1), dp(3), dp(1));
        EditText composer = new EditText(this);
        composer.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT);
        composer.setMaxLines(4);
        composer.setMinHeight(dp(48));
        composer.setTextColor(TEXT);
        composer.setTextSize(16);
        composer.setPadding(dp(10), dp(8), dp(8), dp(8));
        composer.setBackgroundColor(Color.TRANSPARENT);
        composer.setHint("Mesaj yaz");
        composer.setFilters(new InputFilter[]{new InputFilter.LengthFilter(MessageLink.MAX_BYTES)});
        row.addView(composer, new LinearLayout.LayoutParams(0, -2, 1));
        ImageButton attachments = chatIcon(R.drawable.ic_attachment, "Ekler", FOREST, Color.TRANSPARENT,
                this::showAttachments);
        row.addView(attachments, new LinearLayout.LayoutParams(dp(45), dp(48)));
        TextView status = text(relayStatus(false), 12, MUTED);
        chatRelayStatus = status;
        status.setOnClickListener(view -> editRelay());
        status.setPadding(dp(7), 0, dp(7), 0);
        ImageButton send = chatIcon(R.drawable.ic_send_chat, "Gönder", FOREST, MINT,
                () -> sendChat(person, composer, status));
        row.addView(send, new LinearLayout.LayoutParams(dp(45), dp(48)));
        bottom.addView(row, new LinearLayout.LayoutParams(-1, -2));
        bottom.addView(status, new LinearLayout.LayoutParams(-1, -2));
        main.addView(bottom, new LinearLayout.LayoutParams(-1, -2));

        activeTranscript = transcript;
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        setContentView(main);
        main.setFocusableInTouchMode(true);
        main.requestFocus();
        redrawTranscript(person, transcript);
    }

    private void exitChat() {
        View window = getWindow().getDecorView();
        getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(window.getWindowToken(), 0);
        showHome();
    }

    private View chatHeader(String person) {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPaddingRelative(dp(5), 0, dp(7), 0);
        header.setBackgroundColor(FOREST);
        ImageButton back = chatIcon(R.drawable.ic_chat_back, "Sohbetlere dön", Color.WHITE,
                Color.TRANSPARENT, this::exitChat);
        header.addView(back, new LinearLayout.LayoutParams(dp(45), dp(48)));
        TextView title = text(contactName(person), 20, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        callButton(header, R.drawable.ic_voice, "Sesli arama");
        callButton(header, R.drawable.ic_video_call, "Görüntülü arama");
        ImageButton more = chatIcon(R.drawable.ic_more, "Sohbet seçenekleri", Color.WHITE,
                Color.TRANSPARENT, null);
        more.setOnClickListener(view -> {
            PopupMenu menu = new PopupMenu(this, more);
            menu.getMenu().add("Kişiyi sil").setOnMenuItemClickListener(item -> {
                confirmDelete(person);
                return true;
            });
            menu.show();
        });
        header.addView(more, new LinearLayout.LayoutParams(dp(40), dp(48)));
        return header;
    }

    private ImageButton chatIcon(int icon, String label, int tint, int background, Runnable tap) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        button.setColorFilter(tint);
        button.setBackground(ripple(background, 16));
        button.setPadding(0, 0, 0, 0);
        button.setContentDescription(label);
        button.setTooltipText(label);
        if (tap != null) button.setOnClickListener(view -> tap.run());
        return button;
    }

    private void callButton(LinearLayout header, int icon, String label) {
        ImageButton button = chatIcon(icon, label, Color.WHITE, Color.TRANSPARENT,
                () -> notice(label, "Arama özelliği bu test sürümünde henüz etkin değil."));
        header.addView(button, new LinearLayout.LayoutParams(dp(45), dp(48)));
    }

    private void showAttachments() {
        View focused = getCurrentFocus();
        if (focused != null) getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(focused.getWindowToken(), 0);
        android.app.Dialog sheet = new android.app.Dialog(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(14), dp(16), dp(18));
        content.setBackground(surface(Color.WHITE, 24));
        TextView title = text("Sohbete ekle", 18, TEXT);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(8), 0, 0, dp(7));
        content.addView(title);
        LinearLayout first = new LinearLayout(this);
        LinearLayout second = new LinearLayout(this);
        content.addView(first);
        content.addView(second);
        attachmentTile(first, sheet, "Galeri", R.drawable.ic_attach_gallery, 0xFFE1EDF9,
                () -> pickAttachment(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")));
        attachmentTile(first, sheet, "Kamera", R.drawable.ic_attach_camera, 0xFFF6E4EC,
                () -> pickAttachment(new Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)));
        attachmentTile(first, sheet, "Konum", R.drawable.ic_attach_location, 0xFFDAF3E7,
                () -> notice("Konum", "Konum paylaşımı henüz etkin değil."));
        attachmentTile(second, sheet, "Kişi", R.drawable.ic_attach_person, 0xFFE1EDF9,
                () -> pickAttachment(new Intent(Intent.ACTION_PICK, android.provider.ContactsContract.Contacts.CONTENT_URI)));
        attachmentTile(second, sheet, "Belge", R.drawable.ic_attach_document, 0xFFEAE3F6,
                () -> pickAttachment(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")));
        attachmentTile(second, sheet, "Oyun", R.drawable.ic_attach_game, 0xFFF7EDD8,
                () -> notice("Oyun", "Sohbet oyunları henüz etkin değil."));
        sheet.setContentView(content);
        sheet.show();
        android.view.Window window = sheet.getWindow();
        if (window != null) {
            window.setBackgroundDrawableResource(android.R.color.transparent);
            window.setGravity(Gravity.BOTTOM);
            window.setLayout(-1, -2);
        }
    }

    private void attachmentTile(LinearLayout row, android.app.Dialog sheet, String label,
                                int icon, int color, Runnable tap) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setGravity(Gravity.CENTER);
        tile.setFocusable(true);
        tile.setContentDescription(label);
        tile.setBackground(ripple(Color.TRANSPARENT, 16));
        ImageView picture = new ImageView(this);
        picture.setImageResource(icon);
        picture.setColorFilter(FOREST);
        picture.setPadding(dp(10), dp(10), dp(10), dp(10));
        picture.setBackground(surface(color, 15));
        tile.addView(picture, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView caption = text(label, 13, TEXT);
        caption.setGravity(Gravity.CENTER);
        tile.addView(caption, new LinearLayout.LayoutParams(-1, dp(24)));
        row.addView(tile, new LinearLayout.LayoutParams(0, dp(83), 1));
        tile.setOnClickListener(view -> {
            sheet.dismiss();
            tap.run();
        });
    }

    private void pickAttachment(Intent intent) {
        try {
            startActivityForResult(intent, PICK_ATTACHMENT);
        } catch (android.content.ActivityNotFoundException unavailable) {
            notice("Ek seçilemedi", "Bu telefonda uygun bir uygulama bulunamadı.");
        }
    }

    private void sendChat(String person, EditText composer, TextView status) {
        if (!state.contains(ENCRYPTION + person)) {
            status.setText("Bu kişiyle yeni bir davet paylaş.");
            return;
        }
        if (state.getAll().keySet().stream().filter(key -> key.startsWith(MessageService.OUTBOX)).count() >= 50) {
            status.setText("Gönderim kuyruğu dolu. Önce bekleyen mesajların iletilmesini bekle.");
            return;
        }
        String message = composer.getText().toString().trim();
        try {
            long now = System.currentTimeMillis();
            String frame = MessageLink.create(message, DeviceKeys.identity(), person,
                    contactKey(ENCRYPTION, person, "RSA"), now);
            MessageLink link = MessageLink.read(frame, now);
            SharedPreferences.Editor editor = state.edit().putString(MessageService.OUTBOX + link.id, frame);
            save(ChatHistory.append(state, editor, person, message, true, link));
            composer.setText("");
            status.setText(relayStatus(false));
            updateChat(person);
            MessageService.sendQueued();
        } catch (IOException error) {
            composer.setError(error.getMessage());
        } catch (GeneralSecurityException | JSONException | IllegalArgumentException error) {
            status.setText("Mesaj hazırlanamadı. Gerekirse yeniden davet et.");
        }
    }

    private void receiveFrame(String frame, InetSocketAddress source) {
        if (MessageService.transport() == null) return;
        try {
            if (frame.startsWith(InviteReceipt.ACCEPT)) {
                receiveAcceptance(frame, source);
                return;
            }
            if (frame.startsWith(InviteReceipt.ACK)) {
                receiveInvitationAck(frame, source);
                return;
            }
        } catch (IOException | GeneralSecurityException | IllegalArgumentException ignored) {
            // Only authenticated acknowledgments update local state.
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

    private void showContactList() {
        filter = "Tümü";
        query = "";
        showHome();
    }

    private void shareInvitation(String payload, String filename, String title) throws IOException {
        shareFile(InvitationFiles.create(this, payload, filename), InvitationFiles.MIME, title);
    }

    private void shareFile(Uri file, String mime, String title) {
        Intent share = new Intent(Intent.ACTION_SEND).setType(mime)
                .putExtra(Intent.EXTRA_STREAM, file)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        share.setClipData(android.content.ClipData.newUri(getContentResolver(), "CloseCells", file));
        startActivity(Intent.createChooser(share, title));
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
