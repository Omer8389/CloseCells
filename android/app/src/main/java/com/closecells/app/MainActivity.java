package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.text.TextUtils;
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
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;

import com.google.zxing.common.BitMatrix;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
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
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.time.LocalDate;
import java.time.ZoneId;

public final class MainActivity extends Activity {
    private static final int FOREST = Color.rgb(16, 61, 53);
    private static final int CONNECTED_GREEN = Color.rgb(60, 237, 122);
    private static final int MINT = Color.rgb(188, 235, 212);
    private static final int SURFACE = Color.rgb(252, 250, 246);
    private static final int TEXT = Color.rgb(20, 43, 37);
    private static final int MUTED = Color.rgb(83, 105, 99);
    private static final int SEARCH_FILL = Color.rgb(240, 245, 241);
    private static final int FILTER_FILL = Color.rgb(237, 240, 236);
    private static final int HOME_BACKGROUND = 0xFFF5F8F5;
    private static final int HOME_LINE = 0xFFE1EBE4;
    private static final String CONTACT_PREFIX = "contact.";
    private static final String PENDING = "pending-invite";
    private static final String NAME = "profile-name";
    private static final String SIGNING = "signing.";
    private static final String ENCRYPTION = "encryption.";
    private static final String INVITE_LABEL = "Davet ve eşleştirme";

    private static final int OPEN_INVITATION = 41;
    private static final String REMOTE_OUT = "accept.remote.";
    private static final String ACCEPTED = "accept.confirmed.";
    private boolean resumed;
    private ChatAttachments attachments;
    private ProfileMedia profile;
    private final AttachmentPreviews previews = new AttachmentPreviews();
    private PhoneBook phoneBook;
    private FirstRunPermissions permissions;
    private Button p2pModeButton;
    private Button httpsModeButton;
    private String activePerson;
    private LinearLayout activeTranscript;
    private TextView chatRelayStatus;
    private TextView returnToCall;
    private TextView relaySettingsStatus;
    private final SharedPreferences.OnSharedPreferenceChangeListener relayStatusListener = (prefs, key) -> {
        if (InternetRelay.URL_KEY.equals(key) || InternetRelay.ACCESS_KEY.equals(key)
                || InternetRelay.ENABLED_KEY.equals(key) || InternetRelay.P2P_ONLY_KEY.equals(key)
                || PhoneDirectory.REGISTERED_ORIGIN.equals(key)
                || InternetRelay.LAST_SUCCESS_KEY.equals(key) || InternetRelay.ERROR_KEY.equals(key)) {
            updateRelayStatus();
        }
    };

    private final Locale turkish = new Locale("tr", "TR");
    private SharedPreferences state;
    private LinearLayout contacts;
    private ScrollView homeScroll;
    private LinearLayout homeInvites;
    private List<GameStore.PendingInvite> renderedInvites = Collections.emptyList();
    private String filter = "Tümü";
    private String query = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        state = getSharedPreferences("closecells", MODE_PRIVATE);
        profile = new ProfileMedia(this, state);
        permissions = new FirstRunPermissions(this, state);
        phoneBook = new PhoneBook(this, state, this::phoneBookChanged, this::showChat);
        attachments = new ChatAttachments(this, state, this::updateChat);
        attachments.restore(savedInstanceState);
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
            if (person != null) showChat(person);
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

    private final MessageService.Observer messageObserver = new MessageService.Observer() {
        @Override public void messageArrived(String person) {
            updateChat(person);
        }

        @Override public void profileChanged(String person) {
            if (activePerson == null) renderContacts();
        }

        @Override public void routeChanged(String person) {
            if (person.equals(activePerson)) updateRelayStatus();
        }

        @Override public void connectionModeChanged() { updateRelayStatus(); }

        @Override public void incomingCall(String id) {
            if (canShowCall()) startActivity(CallActivity.intent(MainActivity.this, id, false));
        }

        @Override public void activeCallChanged() { updateCallLink(); }

        @Override public boolean isChatVisible(String person) {
            return person.equals(activePerson) && canShowCall();
        }

        private boolean canShowCall() {
            android.os.PowerManager power = getSystemService(android.os.PowerManager.class);
            android.app.KeyguardManager keyguard = getSystemService(android.app.KeyguardManager.class);
            return resumed && power.isInteractive() && !keyguard.isKeyguardLocked();
        }
    };

    @Override
    protected void onStart() {
        super.onStart();
        state.registerOnSharedPreferenceChangeListener(relayStatusListener);
        updateRelayStatus();
        MessageService.attach(messageObserver);
        updateCallLink();
        state.edit().remove(BackgroundStartReceiver.USER_STOPPED).apply();
        startForegroundService(new Intent(this, MessageService.class));
        renderContacts();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        attachments.refreshOpenGame();
        phoneBook.shown();
        if (activePerson != null && messageObserver.isChatVisible(activePerson)) {
            MessageService.markRead(state, activePerson);
            updateChat(activePerson);
        }
        permissions.resume(Intent.ACTION_MAIN.equals(getIntent().getAction()));
    }

    @Override
    protected void onPause() {
        resumed = false;
        profile.stopWatching();
        phoneBook.hidden();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putString("open-chat", activePerson);
        attachments.save(state);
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
        if (request == FirstRunPermissions.REQUEST) this.permissions.result();
        if (request == ChatAttachments.LOCATION) attachments.locationResult();
    }

    @Override
    protected void onStop() {
        super.onStop();
        attachments.stopLocation();
        state.unregisterOnSharedPreferenceChangeListener(relayStatusListener);
        MessageService.detach(messageObserver);
    }

    @Override
    protected void onDestroy() {
        attachments.closeGame();
        previews.close();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (profile.result(request, result, data)) return;
        if (request == PICK_RELAY_SETTINGS) {
            if (result == RESULT_OK && data != null && data.getData() != null) importRelaySettings(data.getData());
            return;
        }
        if (attachments.result(request, result, data)) return;
        if (request != OPEN_INVITATION || result != RESULT_OK || data == null || data.getData() == null) return;
        readInvitation(data.getData());
    }

    private void readInvitation(Uri uri) {
        new Thread(() -> {
            try (InputStream input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException();
                BufferedInputStream buffered = new BufferedInputStream(input);
                if (RelaySettings.hasHeader(buffered)) {
                    RelaySettings settings = RelaySettings.read(buffered);
                    runOnUiThread(() -> reviewRelaySettings(settings));
                    return;
                }
                String link = InvitationFiles.read(buffered);
                runOnUiThread(() -> { if (!isFinishing() && !isDestroyed()) reviewLink(link); });
            } catch (IOException | SecurityException error) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        notice("Dosya açılamadı", "Geçerli bir CloseCells davet veya internet ayar dosyasını seç.");
                    }
                });
            }
        }, "CloseCells davet dosyası").start();
    }

    private void addCallLink(LinearLayout root) {
        returnToCall = text("", 15, Color.WHITE);
        returnToCall.setGravity(Gravity.CENTER);
        returnToCall.setBackgroundColor(0xFF167254);
        returnToCall.setOnClickListener(view -> {
            Calls.Call call = MessageService.currentCall();
            if (call != null) startActivity(CallActivity.intent(this, call.id, false));
            else updateCallLink();
        });
        root.addView(returnToCall, new LinearLayout.LayoutParams(-1, dp(44)));
        updateCallLink();
    }

    private void updateCallLink() {
        Calls.Call call = MessageService.currentCall();
        boolean active = call != null && (call.outgoing || call.stage != Calls.Stage.RINGING);
        returnToCall.setVisibility(active ? View.VISIBLE : View.GONE);
        if (active) returnToCall.setText(call.video ? "Görüntülü görüşmeye dön" : "Sesli görüşmeye dön");
    }

    private void showHome() {
        activePerson = null;
        activeTranscript = null;
        chatRelayStatus = null;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(HOME_BACKGROUND);
        addCallLink(root);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(14), dp(9), dp(12), dp(10));
        bar.setBackgroundColor(FOREST);
        LinearLayout.LayoutParams profileSize = new LinearLayout.LayoutParams(dp(48), dp(48));
        profileSize.setMarginEnd(dp(10));
        bar.addView(profile.homeIcon(), profileSize);
        TextView title = text("CloseCells", 24, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        title.setAutoSizeTextTypeUniformWithConfiguration(15, 24, 1,
                android.util.TypedValue.COMPLEX_UNIT_SP);
        bar.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        action(bar, R.drawable.ic_download_qr, "İndirme barkodu", this::showDownloadQr);
        ImageButton menu = action(bar, R.drawable.ic_more, "Menü", null);
        menu.setOnClickListener(view -> showMenu(menu));
        root.addView(bar);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(16), dp(15), dp(16), dp(12));

        LinearLayout modes = new LinearLayout(this);
        p2pModeButton = modeButton("Sadece P2P yolu", this::selectDirectMode);
        httpsModeButton = modeButton("HTTPS yolu", this::selectHybridMode);
        LinearLayout.LayoutParams directMode = new LinearLayout.LayoutParams(0, dp(48), 1);
        directMode.setMarginEnd(dp(8));
        modes.addView(p2pModeButton, directMode);
        modes.addView(httpsModeButton, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams row = new LinearLayout.LayoutParams(-1, -2);
        row.bottomMargin = dp(10);
        body.addView(modes, row);
        updateModeButtons();

        LinearLayout searchBox = new LinearLayout(this);
        searchBox.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.setPadding(dp(13), 0, dp(12), 0);
        GradientDrawable searchSurface = surface(Color.WHITE, 16);
        searchSurface.setStroke(dp(1), HOME_LINE);
        searchBox.setBackground(searchSurface);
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
        Button inviteButton = modeButton(INVITE_LABEL, this::showInviteMenu);
        inviteButton.setTextColor(FOREST);
        inviteButton.setBackground(ripple(0xFFDDEFE6, 18));
        Drawable inviteIcon = getDrawable(R.drawable.ic_attach_person).mutate();
        inviteIcon.setTint(FOREST);
        inviteIcon.setBounds(0, 0, dp(19), dp(19));
        inviteButton.setCompoundDrawablesRelative(inviteIcon, null, null, null);
        inviteButton.setPadding(dp(14), 0, dp(14), 0);
        LinearLayout.LayoutParams inviteSize = new LinearLayout.LayoutParams(-1, dp(48));
        inviteSize.topMargin = dp(11);
        body.addView(inviteButton, inviteSize);
        root.addView(body);
        ScrollView list = new ScrollView(this);
        homeScroll = list;
        LinearLayout homeList = new LinearLayout(this);
        homeList.setOrientation(LinearLayout.VERTICAL);
        homeList.setPadding(dp(16), 0, dp(16), dp(12));
        homeInvites = new LinearLayout(this);
        homeInvites.setOrientation(LinearLayout.VERTICAL);
        homeList.addView(homeInvites, new LinearLayout.LayoutParams(-1, -2));
        renderedInvites = Collections.emptyList();
        contacts = new LinearLayout(this);
        contacts.setOrientation(LinearLayout.VERTICAL);
        homeList.addView(contacts, new LinearLayout.LayoutParams(-1, -2));
        list.addView(homeList);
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

    private void phoneBookChanged() {
        if (activePerson == null) renderContacts();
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
        if (activePerson == null) renderGameInvites();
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
        if (!filter.equals("Kişiler")) {
            String search = query.trim().toLowerCase(turkish);
            for (String group : GroupChat.rooms(state)) {
                String title = GroupChat.title(state, group);
                if (!title.isEmpty() && title.toLowerCase(turkish).contains(search)) people.add(group);
            }
        }
        java.text.Collator collator = java.text.Collator.getInstance(turkish);
        Collections.sort(people, (a, b) -> collator.compare(chatName(a), chatName(b)));
        for (String person : people) {
            GroupChat.Room group = GroupChat.get(state, person);
            String name = group == null ? contactName(person) : group.title();
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(11), dp(10), dp(12), dp(10));

            String initial = name.substring(0, name.offsetByCodePoints(0, 1)).toUpperCase(turkish);
            TextView avatar = text(initial, 19, FOREST);
            avatar.setGravity(Gravity.CENTER);
            avatar.setTypeface(null, Typeface.BOLD);
            avatar.setBackground(surface(MINT, 24));
            avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            row.addView(group == null ? profile.contactIcon(person, name, avatar, previews) : avatar,
                    new LinearLayout.LayoutParams(dp(48), dp(48)));

            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setPaddingRelative(dp(12), 0, 0, 0);
            TextView nameLabel = text(name, 16, TEXT);
            nameLabel.setTypeface(null, Typeface.BOLD);
            nameLabel.setSingleLine(true);
            nameLabel.setEllipsize(TextUtils.TruncateAt.END);
            labels.addView(nameLabel);
            JSONArray messages = ChatHistory.read(state, person);
            JSONObject last = messages.optJSONObject(messages.length() - 1);
            String number = state.getString(PhoneDirectory.LOCAL_NUMBER + person, "");
            String subtitle;
            if (last != null) {
                String sender = last.optString("senderName");
                subtitle = sender.isEmpty() ? last.optString("text") : sender + ": " + last.optString("text");
            } else if (group != null) subtitle = group.members().size() + " üye";
            else subtitle = number.isEmpty() ? "Mesaj yaz" : number;
            TextView summary = text(subtitle, 13, MUTED);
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
            row.setBackground(ripple(Color.WHITE, 16));
            row.setFocusable(true);
            row.setOnClickListener(view -> showChat(person));
            if (group == null) row.setOnLongClickListener(view -> { confirmDelete(person); return true; });
            LinearLayout.LayoutParams rowSize = new LinearLayout.LayoutParams(-1, -2);
            rowSize.bottomMargin = dp(6);
            contacts.addView(row, rowSize);
        }
        boolean hasPending = renderPendingContacts();
        if (people.isEmpty() && !hasPending) {
            String message = !query.isEmpty() ? "Eşleşen kişi veya grup yok."
                    : filter.equals("Gruplar") ? "Grup oluşturmak için ⋮ menüsünden Yeni grup’u seç."
                    : "Kişi eklemek için Davet ve eşleştirme düğmesine dokun.";
            TextView empty = text(message, 14, MUTED);
            empty.setPadding(dp(2), dp(12), dp(2), dp(8));
            contacts.addView(empty);
        }
    }

    private void renderGameInvites() {
        List<GameStore.PendingInvite> invites = GameStore.pendingInvites(state.getAll());
        if (invites.equals(renderedInvites)) return;
        boolean newInvite = !renderedInvites.containsAll(invites);
        renderedInvites = invites;
        homeInvites.removeAllViews();
        for (GameStore.PendingInvite invite : invites) {
            int accent = gameInviteAccent(invite.kind());
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(14), dp(14), dp(14), dp(12));
            card.setBackground(surface(gameInviteFill(invite.kind()), 17));
            LinearLayout heading = new LinearLayout(this);
            heading.setGravity(Gravity.CENTER_VERTICAL);
            heading.addView(cardIcon(R.drawable.ic_attach_game, accent), new LinearLayout.LayoutParams(dp(50), dp(50)));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setPaddingRelative(dp(11), 0, 0, 0);
            labels.addView(text("Oyun daveti", 13, accent));
            TextView title = text(invite.kind().title, 20, TEXT);
            title.setTypeface(null, Typeface.BOLD);
            labels.addView(title);
            labels.addView(text(contactName(invite.peer()), 14, MUTED));
            heading.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
            card.addView(heading);

            LinearLayout buttons = new LinearLayout(this);
            buttons.setPadding(0, dp(10), 0, 0);
            Button accept = modeButton("Kabul et", () -> attachments.respondToGame(invite, true));
            accept.setBackground(ripple(accent, 11));
            accept.setTextColor(Color.WHITE);
            LinearLayout.LayoutParams acceptSize = new LinearLayout.LayoutParams(0, dp(48), 1);
            acceptSize.setMarginEnd(dp(8));
            buttons.addView(accept, acceptSize);
            Button decline = modeButton("Reddet", () -> attachments.respondToGame(invite, false));
            decline.setBackground(ripple(Color.WHITE, 11));
            decline.setTextColor(accent);
            buttons.addView(decline, new LinearLayout.LayoutParams(0, dp(48), 1));
            card.addView(buttons);
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
            size.bottomMargin = dp(12);
            homeInvites.addView(card, size);
        }
        if (newInvite) {
            ScrollView list = homeScroll;
            list.post(() -> {
                if (activePerson == null && homeScroll == list) list.scrollTo(0, 0);
            });
        }
    }

    private boolean renderPendingContacts() {
        if (filter.equals("Gruplar")) return false;
        String filterText = query.trim().toLowerCase(turkish);
        boolean drawn = false;
        for (java.util.Map.Entry<String, String> entry : phoneBook.pending().entrySet()) {
            String number = entry.getKey();
            String name = entry.getValue();
            if (!name.toLowerCase(turkish).contains(filterText) && !number.contains(filterText)) continue;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12), dp(8), dp(12), dp(8));
            row.setBackground(ripple(Color.TRANSPARENT, 12));
            row.setFocusable(true);
            row.addView(text(name, 16, TEXT));
            row.addView(text(number + " · Eşleştirmek için dokun", 13, MUTED));
            row.setOnClickListener(view -> phoneBook.refreshNumber(number));
            row.setOnLongClickListener(view -> {
                new AlertDialog.Builder(this).setTitle("Kişiyi sil")
                        .setMessage(name)
                        .setNegativeButton("Vazgeç", null)
                        .setPositiveButton("Sil", (dialog, which) -> phoneBook.deletePending(number)).show();
                return true;
            });
            contacts.addView(row);
            drawn = true;
        }
        return drawn;
    }

    private void showMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add("Yeni grup").setOnMenuItemClickListener(item -> {
            showNewGroup(); return true;
        });
        menu.getMenu().add("Ayarlar").setOnMenuItemClickListener(item -> {
            new AlertDialog.Builder(this).setTitle("Ayarlar")
                    .setItems(new String[]{"Görünen ad", "İnternet aktarımı",
                            "Bildirim ve arama izinleri", "Arama bağlantısı", "Kilit ekranı aramaları"}, (dialog, choice) -> {
                        if (choice == 0) editName(() -> notice("Ayarlar", "Görünen ad kaydedildi."));
                        else if (choice == 1) editRelay();
                        else if (choice == 2) permissions.showOverview(false);
                        else if (choice == 3) CallSettings.show(this, state);
                        else permissions.openLockScreenSettings();
                    }).show();
            return true;
        });
        menu.show();
    }

    private void showNewGroup() {
        if (!GroupChat.available(state, InternetRelay.origin(state))) {
            notice("Yeni grup", "Grup oluşturmak için aile anahtarıyla HTTPS yolunu aç.");
            return;
        }
        List<String> people = new ArrayList<>();
        for (String key : state.getAll().keySet()) {
            if (!key.startsWith(CONTACT_PREFIX)) continue;
            String peer = key.substring(CONTACT_PREFIX.length());
            if (GroupChat.eligible(state, peer)) people.add(peer);
        }
        if (people.isEmpty()) {
            notice("Yeni grup", "Önce Davet ve eşleştirme ile bir kişi ekle.");
            return;
        }
        if (!PairingLink.validName(state.getString(NAME, ""))) {
            editName(this::showNewGroup);
            return;
        }
        java.text.Collator collator = java.text.Collator.getInstance(turkish);
        people.sort((a, b) -> collator.compare(contactName(a), contactName(b)));
        LinearLayout fields = new LinearLayout(this);
        fields.setOrientation(LinearLayout.VERTICAL);
        fields.setPadding(dp(20), 0, dp(20), dp(8));
        EditText name = new EditText(this);
        name.setSingleLine(true);
        name.setHint("Grup adı");
        name.setFilters(new InputFilter[]{new InputFilter.LengthFilter(40)});
        fields.addView(name);
        TextView instruction = text("Gruba eklenecek kişileri seç", 14, MUTED);
        instruction.setPadding(0, dp(10), 0, dp(4));
        fields.addView(instruction);
        java.util.LinkedHashSet<String> selected = new java.util.LinkedHashSet<>();
        for (String peer : people) {
            CheckBox option = new CheckBox(this);
            option.setMinHeight(dp(44));
            option.setText(contactName(peer));
            option.setOnCheckedChangeListener((view, checked) -> {
                if (checked) selected.add(peer);
                else selected.remove(peer);
            });
            fields.addView(option);
        }
        TextView feedback = text("", 14, MUTED);
        feedback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        fields.addView(feedback);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Yeni grup").setView(scroll)
                .setNegativeButton("Vazgeç", null).setPositiveButton("Oluştur", null).create();
        dialog.setOnShowListener(unused -> {
            Button create = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            create.setOnClickListener(view -> {
                String title = name.getText().toString().trim();
                if (!PairingLink.validName(title)) {
                    name.setError("Geçerli bir grup adı gir.");
                    return;
                }
                List<String> members = new ArrayList<>(selected);
                if (members.isEmpty() || members.size() >= GroupChat.MAX_MEMBERS) {
                    feedback.setText("1 ile " + (GroupChat.MAX_MEMBERS - 1) + " arasında kişi seç.");
                    return;
                }
                feedback.setText("Grup davetleri hazırlanıyor…");
                dialog.setCancelable(false);
                Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
                cancel.setEnabled(false);
                runGroupWork(create, () -> GroupChat.create(state, title, members), batch -> {
                    dialog.dismiss();
                    showChat(batch.room().id());
                }, error -> {
                    feedback.setText(error);
                    dialog.setCancelable(true);
                    cancel.setEnabled(true);
                });
            });
        });
        dialog.show();
    }

    private void showGroupMembers(GroupChat.Room room) {
        String[] names = room.members().values().stream().map(GroupChat.Member::name).toArray(String[]::new);
        java.util.Arrays.sort(names, java.text.Collator.getInstance(turkish));
        new AlertDialog.Builder(this).setTitle("Grup üyeleri").setItems(names, null)
                .setPositiveButton("Kapat", null).show();
    }

    private static final int PICK_RELAY_SETTINGS = 108;

    private String relayStatus(boolean settings) {
        if (InternetRelay.p2pOnly(state)) {
            return settings ? "Sadece P2P etkin. P2P kapandığında HTTPS otomatik açılır."
                    : "Sadece P2P";
        }
        if (!InternetRelay.enabled(state)) {
            return settings ? "HTTPS kapalı. Açık P2P bağlantıları çalışmaya devam eder." : "HTTPS aktarımı kapalı";
        }
        String error = state.getString(InternetRelay.ERROR_KEY, "");
        if (!error.isEmpty()) return error;
        long last = state.getLong(InternetRelay.LAST_SUCCESS_KEY, 0);
        if (last == 0) return "HTTPS aktarıcısına bağlanılıyor…";
        if (!InternetRelay.canSync(state)) return "HTTPS bağlı · Mesajlaşmak için aile anahtarını gir";
        if (settings) return "Aktarıcı bağlı · "
                + android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(last));
        return "İnternet aktarımı bağlı";
    }

    private void updateRelayStatus() {
        updateModeButtons();
        if (chatRelayStatus != null) chatRelayStatus.setText(chatConnectionStatus());
        if (relaySettingsStatus != null) relaySettingsStatus.setText(relayStatus(true));
    }

    private String chatConnectionStatus() {
        GroupChat.Room group = GroupChat.get(state, activePerson);
        if (group != null && !GroupChat.available(state, group.origin())) return "Grubun HTTPS aktarıcısına bağlan";
        String base = relayStatus(false);
        if (group != null) return base;
        String direct = MessageService.directStatus(activePerson);
        return direct.isEmpty() ? base : base + "\n" + direct;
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
        access.setHint("Özel aktarıcı aile anahtarı (isteğe bağlı)");
        access.setText(state.getString(InternetRelay.ACCESS_KEY, ""));
        fields.addView(access, new LinearLayout.LayoutParams(-1, -2));

        ScrollView scroll = new ScrollView(this);
        scroll.addView(fields);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("İnternet aktarımı")
                .setView(scroll).setNegativeButton("Kapat", null)
                .setPositiveButton("Kaydet ve bağlan", null);
        boolean enabled = InternetRelay.enabled(state);
        builder.setNeutralButton(enabled ? "HTTPS’i kapat" : "HTTPS’i aç", (d, w) -> {
            if (enabled) {
                state.edit().putBoolean(InternetRelay.ENABLED_KEY, false)
                        .remove(InternetRelay.LAST_SUCCESS_KEY).remove(InternetRelay.ERROR_KEY).apply();
                MessageService.sendQueued();
            } else selectHybridMode();
        });
        AlertDialog dialog = builder.create();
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
                    if (!token.isEmpty() && !RelaySettings.validAccessKey(token)) {
                        access.setError("Geçerli aile erişim anahtarını gir.");
                        return;
                    }
                    saveRelaySettings(origin, token);
                    updateRelayStatus();
                }));
        dialog.show();
    }

    private void saveRelaySettings(String origin, String token) {
        MessageService.selectHybrid();
        state.edit().putString(InternetRelay.URL_KEY, origin).putString(InternetRelay.ACCESS_KEY, token)
                .putBoolean(InternetRelay.ENABLED_KEY, true).remove(InternetRelay.P2P_ONLY_KEY)
                .remove(InternetRelay.LAST_SUCCESS_KEY)
                .remove(InternetRelay.ERROR_KEY).apply();
        MessageService.sendQueued();
    }

    private void importRelaySettings(Uri file) {
        new Thread(() -> {
            try (InputStream in = getContentResolver().openInputStream(file)) {
                if (in == null) throw new IOException("CloseCells internet ayar dosyasını seç.");
                RelaySettings settings = RelaySettings.read(in);
                runOnUiThread(() -> reviewRelaySettings(settings));
            } catch (IOException | SecurityException unavailable) {
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) notice("Ayar dosyası açılamadı",
                            "CloseCells internet ayar dosyasını seç. Dosyada HTTPS adresi ve aile anahtarı bulunmalı.");
                });
            }
        }, "CloseCells ayar dosyası").start();
    }

    private void reviewRelaySettings(RelaySettings settings) {
        if (isFinishing() || isDestroyed()) return;
        new AlertDialog.Builder(this).setTitle("Bu aktarıcıyı kullan")
                .setMessage(settings.origin + "\n\nBu adresi tanıyorsan ayarları onayla.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Kullan", (dialog, which) -> {
                    saveRelaySettings(settings.origin, settings.accessKey);
                    editRelay();
                }).show();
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
                        ShareSheet.file(this, InvitationFiles.createSettings(this, settings),
                                InvitationFiles.MIME, "İnternet ayarlarını paylaş");
                    } catch (IOException error) {
                        notice("Ayarlar paylaşılamadı", "Dosyayı hazırlamak için tekrar dene.");
                    }
                }).show();
    }

    private Button modeButton(String label, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setTextSize(14);
        button.setTextColor(TEXT);
        button.setTypeface(null, Typeface.BOLD);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setStateListAnimator(null);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void updateModeButtons() {
        if (p2pModeButton == null || httpsModeButton == null) return;
        boolean p2pOnly = InternetRelay.p2pOnly(state);
        boolean p2pReady = p2pOnly && MessageService.manualConnected();
        boolean httpsReady = MessageService.hybridConnected()
                && state.getLong(InternetRelay.LAST_SUCCESS_KEY, 0) > 0
                && state.getString(InternetRelay.ERROR_KEY, "").isEmpty();
        updateModeButton(p2pModeButton, p2pReady);
        updateModeButton(httpsModeButton, httpsReady);
    }

    private void updateModeButton(Button button, boolean connected) {
        button.setBackground(ripple(connected ? CONNECTED_GREEN : 0xFFE5EEE8, 16));
        button.setSelected(connected);
        button.setContentDescription(button.getText() + (connected ? ", bağlı" : ", bağlantı etkin değil"));
    }

    private void selectHybridMode() {
        MessageService.selectHybrid();
        InternetRelay.enableHybrid(state);
        MessageService.sendQueued();
        updateRelayStatus();
    }

    private void selectDirectMode() {
        if (!InternetRelay.p2pOnly(state) && MessageService.manualConnected()) {
            state.edit().putBoolean(InternetRelay.P2P_ONLY_KEY, true).apply();
            MessageService.sendQueued();
            return;
        }
        ManualConnections.Prepared prepared = MessageService.preparedDirect();
        String status = MessageService.directInvitationStatus();
        String text = "Bir davet paketi gönder veya sana gelen davet ya da yanıt dosyasını aç. "
                + "P2P bağlantısı kurulunca HTTPS kapanır. Davet ve yanıtı 12 dakika içinde aç.";
        if (!status.isEmpty()) text += "\n\n" + status;
        String diagnostic = MessageService.directDiagnostic();
        if (!diagnostic.isEmpty()) text += "\n\n" + diagnostic;
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("Sadece P2P yolu").setMessage(text)
                .setPositiveButton("Davet gönder", (d, which) -> withName(this::prepareDirectOffer))
                .setNegativeButton("Davet veya yanıt aç", (d, which) -> openInvitation());
        if (prepared != null) dialog.setNeutralButton("Hazır paketi paylaş", (d, which) -> shareDirect(prepared));
        else if (InternetRelay.p2pOnly(state)) {
            dialog.setNeutralButton("P2P’yi kapat", (d, which) -> selectHybridMode());
        }
        dialog.show();
    }

    private void prepareDirectOffer() {
        notifyShort("P2P daveti hazırlanıyor…");
        MessageService.inviteDirect(state.getString(NAME, ""), this::shareDirect, this::directInviteError);
    }

    private void shareDirect(ManualConnections.Prepared prepared) {
        if (isFinishing() || isDestroyed()) return;
        if (prepared != MessageService.preparedDirect()) {
            directInviteError("Davet artık açık değil. Etkin ağda yeni bir davet oluştur.");
            return;
        }
        try {
            shareInvitation(prepared.wire, prepared.answer ? "CloseCells-P2P-Yanit.closecells"
                    : "CloseCells-P2P-Davet.closecells",
                    prepared.answer ? "P2P yanıtını paylaş" : "P2P davetini paylaş");
        } catch (IOException | RuntimeException failure) {
            android.util.Log.w("CloseCells", "P2P invitation share failed", failure);
            directInviteError("Dosya paylaşımı açılamadı. Sadece P2P yolu menüsünden tekrar dene.");
        }
    }

    private void directInviteError(String message) {
        if (!isFinishing() && !isDestroyed()) notice("P2P bağlantısı", message);
    }

    private void reviewDirect(String wire) throws IOException, GeneralSecurityException {
        DirectInvite invite = DirectInvite.read(wire, System.currentTimeMillis());
        if (invite.identity.fingerprint.equals(PairingLink.fingerprint(DeviceKeys.identity().getPublic()))) {
            throw new IOException("Bu paketi diğer telefonda aç.");
        }
        new AlertDialog.Builder(this).setTitle(invite.offer() ? "P2P daveti" : "P2P yanıtı")
                .setMessage(invite.identity.name + "\nCihaz kodu " + verificationCode(invite.identity.fingerprint)
                        + "\nKodu karşı taraftan doğrula.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton(invite.offer() ? "Yanıtı hazırla" : "Bağlan", (d, which) -> {
                    if (invite.offer()) {
                        withName(() -> {
                            notifyShort("P2P yanıtı hazırlanıyor…");
                            MessageService.respondDirect(invite, state.getString(NAME, ""),
                                    this::shareDirect, this::directInviteError);
                        });
                    } else {
                        try {
                            MessageService.applyDirectAnswer(invite);
                            notifyShort("P2P bağlantısı kuruluyor…");
                        } catch (IOException failure) {
                            directInviteError(failure.getMessage());
                        }
                    }
                }).show();
    }

    private void showInviteMenu() {
        new AlertDialog.Builder(this).setTitle(INVITE_LABEL)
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
            if (rawLink.startsWith(DirectInvite.PREFIX)) {
                reviewDirect(rawLink);
                return;
            }
            if (rawLink.startsWith(InviteReceipt.ACK)) {
                if (!completeInvitationAck(rawLink)) {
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
                .setPositiveButton("Uzaktan kabul", (dialog, which) -> withName(() -> acceptInvite(invite, rawLink)))
                .show();
    }

    private void acceptInvite(PairingLink invite, String rawLink) {
        try {
            if (invite.expiresAt <= System.currentTimeMillis()) {
                notice("Davetin süresi doldu", "Gönderenden yeni bir davet iste.");
                return;
            }
            String response = PairingLink.respond(invite, state.getString(NAME, ""),
                    DeviceKeys.identity(), DeviceKeys.messageKeys().getPublic());
            save(state.edit().putString(REMOTE_OUT + invite.nonce, rawLink + "\n" + response));
            shareInvitation(response, "CloseCells-Kabul.closecells", "Kabul dosyasını davet sahibine gönder");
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

    private boolean completeInvitationAck(String frame)
            throws GeneralSecurityException, IOException {
        String[] fields = frame.split(":", 3);
        if (fields.length != 3 || fields[1].length() != 36) return false;
        String key = REMOTE_OUT + fields[1];
        String stored = state.getString(key, "");
        int separator = stored.indexOf('\n');
        if (separator < 0) return false;
        long now = System.currentTimeMillis();
        PairingLink invite = PairingLink.read(stored.substring(0, separator), now);
        PairingLink response = PairingLink.read(stored.substring(separator + 1), now);
        if (!response.answers(invite) || !InviteReceipt.verifies(frame, response, invite.signingKey)) return false;
        save(saveContact(state.edit(), invite).remove(key));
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

    private String chatName(String id) {
        String group = GroupChat.title(state, id);
        return group.isEmpty() ? contactName(id) : group;
    }

    private void confirmDelete(String person) {
        new AlertDialog.Builder(this).setTitle("Kişiyi sil")
                .setMessage(contactName(person) + " ve bu telefondaki sohbet geçmişi silinecek.")
                .setNegativeButton("Vazgeç", null).setPositiveButton("Sil", (dialog, which) -> {
                    try {
                        SharedPreferences.Editor editor = state.edit().remove(CONTACT_PREFIX + person)
                                .remove(SIGNING + person).remove(ENCRYPTION + person).remove(ChatHistory.PREFIX + person);
                        GameStore.forget(state, editor, person);
                        String photoId = ProfileSync.remoteId(state, person, "i");
                        String videoId = ProfileSync.remoteId(state, person, "v");
                        ProfileSync.forget(editor, person);
                        save(editor);
                        if (!photoId.isEmpty()) AttachmentFiles.clean(this, photoId);
                        if (!videoId.isEmpty()) AttachmentFiles.clean(this, videoId);
                        MessageService.forgetDirectPeer(person);
                        MessageService.markRead(state, person);
                        if (person.equals(activePerson)) exitChat();
                        else renderContacts();
                    } catch (IOException error) {
                        notice("Kişi silinemedi", "Telefonun depolama alanını kontrol et.");
                    }
                }).show();
    }

    private void redrawTranscript(String person, LinearLayout transcript, boolean showLatest) {
        TranscriptScroll scroll = (TranscriptScroll) transcript.getParent();
        if (showLatest || !scroll.canScrollVertically(1)) scroll.followLatest = true;
        transcript.removeAllViews();
        var messages = ChatHistory.chronological(ChatHistory.read(state, person));
        if (messages.isEmpty()) transcript.addView(text("Henüz mesaj yok.", 15, MUTED));

        ZoneId zone = ZoneId.systemDefault();
        LocalDate today = LocalDate.now(zone);
        LocalDate previous = null;
        boolean first = true;
        for (ChatHistory.Row row : messages) {
            JSONObject item = row.message();
            long time = item.optLong("time");
            LocalDate day = ChatDates.day(time, zone);
            if (first || !Objects.equals(day, previous)) {
                addDayHeading(transcript, ChatDates.heading(day, today));
                previous = day;
                first = false;
            }
            addMessageBubble(person, transcript, row, ChatDates.time(time, zone));
        }
    }

    private static final class TranscriptScroll extends ScrollView {
        private boolean followLatest;

        TranscriptScroll(android.content.Context context) { super(context); }

        @Override protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
            if (oldHeight > 0 && getChildCount() != 0
                    && getScrollY() + oldHeight >= getChildAt(0).getBottom() + getPaddingBottom()) {
                followLatest = true;
            }
            super.onSizeChanged(width, height, oldWidth, oldHeight);
        }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (followLatest && getChildCount() != 0) {
                followLatest = false;
                scrollTo(0, getChildAt(0).getBottom());
            }
        }
    }

    private void addDayHeading(LinearLayout transcript, String caption) {
        TextView day = text(caption, 12, MUTED);
        day.setTypeface(null, Typeface.BOLD);
        day.setPadding(dp(10), dp(4), dp(10), dp(4));
        day.setBackground(surface(FILTER_FILL, 12));
        if (android.os.Build.VERSION.SDK_INT >= 28) day.setAccessibilityHeading(true);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, -2);
        size.gravity = Gravity.CENTER_HORIZONTAL;
        size.setMargins(0, dp(6), 0, dp(9));
        transcript.addView(day, size);
    }

    private void addMessageBubble(String person, LinearLayout transcript, ChatHistory.Row row, String clock) {
        JSONObject item = row.message();
        boolean outgoing = item.optBoolean("outgoing");
        String content = item.optString("content");
        GameEvent game = invitation(content);
        LinearLayout bubble = new LinearLayout(this);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(dp(11), dp(7), dp(11), dp(7));
        int fill = game == null ? (outgoing ? MINT : Color.rgb(227, 237, 249)) : gameInviteFill(game.kind());
        bubble.setBackground(ripple(fill, 14));
        String sender = item.optString("senderName");
        if (!sender.isEmpty()) {
            TextView senderLabel = text(sender, 13, FOREST);
            senderLabel.setTypeface(null, Typeface.BOLD);
            bubble.addView(senderLabel);
        }
        String direction = outgoing ? "↑↑ " : "↓ ";
        View card = game == null ? attachmentCard(person, item, direction) : gameInviteCard(person, game, direction);
        if (card == null) {
            String message = content.startsWith("G|") ? "XOX · Önceki oyun kaydı" : item.optString("text");
            TextView body = text(direction + message, 16, TEXT);
            body.setMaxWidth(Math.min(dp(320), getResources().getDisplayMetrics().widthPixels * 7 / 10));
            bubble.addView(body);
        } else {
            bubble.addView(card);
        }
        String detail = clock;
        if (outgoing && !clock.isEmpty()) {
            String id = item.optString("id");
            String delivery = item.optBoolean("delivered") ? "Teslim edildi"
                    : state.contains(MessageService.OUTBOX + id)
                        || (GroupChat.exists(state, person) && GroupChat.hasPending(state, id, null))
                        ? "Bekliyor" : "Teslim edilmedi";
            String path = item.optString("deliveryPath", "");
            detail += " · " + delivery;
            if ("P2P".equals(path) || "HTTPS".equals(path)) detail += " · " + path;
        }
        if (!detail.isEmpty()) bubble.addView(text(detail, 11, MUTED));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, -2);
        size.gravity = outgoing ? Gravity.END : Gravity.START;
        size.bottomMargin = dp(7);
        transcript.addView(bubble, size);
        bubble.setFocusable(true);
        if (!content.isEmpty()) bubble.setOnClickListener(view -> attachments.open(person, item));
        bubble.setOnLongClickListener(view -> {
            showMessageActions(person, row);
            return true;
        });
    }

    private static GameEvent invitation(String wire) {
        if (!wire.startsWith("B|")) return null;
        try {
            GameEvent event = GameEvent.read(wire);
            return event.action() == 'I' ? event : null;
        } catch (IOException invalid) {
            return null;
        }
    }

    private static int gameInviteFill(GameEvent.Kind kind) {
        return switch (kind) {
            case CHESS -> 0xFFEDE3FA;
            case DRAUGHTS -> 0xFFDDF2E5;
            case FLEET -> 0xFFD9EDF9;
            case REVERSI -> 0xFFF8E5D2;
        };
    }

    private static int gameInviteAccent(GameEvent.Kind kind) {
        return switch (kind) {
            case CHESS -> 0xFF623D8A;
            case DRAUGHTS -> 0xFF235F43;
            case FLEET -> 0xFF1E5778;
            case REVERSI -> 0xFF8E4A24;
        };
    }

    private ImageView cardIcon(int icon, int accent) {
        ImageView symbol = new ImageView(this);
        symbol.setImageResource(icon);
        symbol.setColorFilter(Color.WHITE);
        symbol.setBackground(surface(accent, 11));
        symbol.setPadding(dp(9), dp(9), dp(9), dp(9));
        symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return symbol;
    }

    private View attachmentCard(String person, JSONObject item, String direction) {
        String wire = item.optString("content");
        String title;
        String detail;
        String action;
        int icon;
        int accent;
        java.io.File media = null;
        boolean video = false;
        if ("F".equals(wire) && ChatContent.uuid(item.optString("id"))) {
            String id = ChatAttachments.fileId(person, item);
            AttachmentFiles.Info file = AttachmentFiles.ready(this, id);
            String original = item.optString("text");
            boolean photo = "Fotoğraf".equals(original);
            video = "Video".equals(original);
            title = photo ? "Fotoğraf" : video ? "Video" : "Belge";
            icon = photo ? R.drawable.ic_attach_gallery : video ? R.drawable.ic_video_feed
                    : R.drawable.ic_attach_document;
            accent = photo ? 0xFF286B5E : video ? 0xFF315781 : 0xFF63458A;
            detail = file == null ? "" : file.name;
            action = file == null ? "Dosya bulunamadı" : "Dosya seçenekleri";
            if (file != null && (photo || video)) media = AttachmentFiles.file(this, id, ".ready");
        } else if (wire.startsWith("L|") || wire.startsWith("C|")) {
            ChatContent attachment;
            try {
                attachment = ChatContent.read(wire);
            } catch (IOException invalid) {
                return null;
            }
            boolean location = "L".equals(attachment.kind);
            title = location ? "Konum" : "Kişi";
            detail = location ? String.format(Locale.ROOT, "%.5f, %.5f",
                    Double.parseDouble(attachment.first), Double.parseDouble(attachment.second))
                    : attachment.first + "\n" + attachment.second;
            action = location ? "Haritada aç" : "Rehbere ekle";
            icon = location ? R.drawable.ic_attach_location : R.drawable.ic_attach_person;
            accent = location ? 0xFF27644C : 0xFF305B86;
        } else {
            return null;
        }

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        int width = Math.min(dp(254), getResources().getDisplayMetrics().widthPixels * 7 / 10);
        card.setLayoutParams(new LinearLayout.LayoutParams(width, -2));
        if (media != null) {
            FrameLayout frame = new FrameLayout(this);
            frame.setBackground(surface(accent, 11));
            frame.setClipToOutline(true);
            if (!video) {
                frame.addView(cardIcon(icon, accent),
                        new FrameLayout.LayoutParams(dp(54), dp(54), Gravity.CENTER));
            }
            ImageView photo = new ImageView(this);
            photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            photo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            frame.addView(photo, new FrameLayout.LayoutParams(-1, -1));
            if (video) {
                ImageView play = cardIcon(R.drawable.ic_video_feed, 0xD9213449);
                frame.addView(play, new FrameLayout.LayoutParams(dp(49), dp(49), Gravity.CENTER));
            }
            LinearLayout.LayoutParams previewSize = new LinearLayout.LayoutParams(-1, dp(138));
            previewSize.bottomMargin = dp(8);
            card.addView(frame, previewSize);
            previews.load(media, video, photo);
        }
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(cardIcon(icon, accent), new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPaddingRelative(dp(9), 0, 0, 0);
        TextView heading = text(direction + title, 16, TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        labels.addView(heading);
        if (!detail.isEmpty()) {
            TextView info = text(detail, 13, TEXT);
            info.setMaxLines(2);
            info.setEllipsize(android.text.TextUtils.TruncateAt.END);
            labels.addView(info);
        }
        labels.addView(text(action, 12, accent));
        row.addView(labels, new LinearLayout.LayoutParams(0, -2, 1));
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));
        return card;
    }

    private View gameInviteCard(String peer, GameEvent game, String direction) {
        GameEvent.Kind kind = game.kind();
        int accent = gameInviteAccent(kind);
        LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(0, dp(3), dp(2), dp(5));
        ImageView symbol = cardIcon(R.drawable.ic_attach_game, accent);
        card.addView(symbol, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPaddingRelative(dp(10), 0, 0, 0);
        labels.addView(text(direction + "Oyun daveti", 12, accent));
        TextView name = text(kind.title, 17, TEXT);
        name.setTypeface(null, Typeface.BOLD);
        labels.addView(name);
        String action = "Oyunu aç";
        try {
            GameMatch match = GameStore.read(state, peer, game.id());
            if (match != null) {
                if (match.ended()) action = "Oyun sonlandırıldı";
                else if (match.invitation == 'D') action = "Davet reddedildi";
                else if (match.awaitsLocalDecision()) action = "Daveti aç";
                else if (!match.accepted()) action = "Yanıt bekleniyor";
            }
        } catch (IOException | IllegalArgumentException invalid) {
            action = "Oyun kaydı açılamıyor";
        }
        labels.addView(text(action, 12, accent));
        card.addView(labels);
        return card;
    }

    private void showMessageActions(String person, ChatHistory.Row row) {
        new AlertDialog.Builder(this).setTitle("Mesaj seçenekleri")
                .setItems(new String[]{"Başka uygulamada paylaş", "Sil"}, (dialog, choice) -> {
                    if (choice == 0) shareMessage(person, row.message());
                    else confirmDeleteMessage(person, row.message(), row.originalIndex());
                }).setNegativeButton("Vazgeç", null).show();
    }

    private void shareMessage(String person, JSONObject item) {
        String wire = item.optString("content");
        try {
            if ("F".equals(wire)) {
                String id = ChatAttachments.fileId(person, item);
                AttachmentFiles.Info file = AttachmentFiles.ready(this, id);
                if (file == null) {
                    notice("Dosya paylaşılamadı", "Dosya henüz indirilmemiş veya bu telefonda bulunamadı.");
                    return;
                }
                ShareSheet.file(this, AttachmentFiles.uri(this, id, false), file.mime, "Mesajı paylaş");
                return;
            }
            String message = item.optString("text");
            if (wire.startsWith("L|")) {
                ChatContent location = ChatContent.read(wire);
                message = "https://www.google.com/maps/search/?api=1&query="
                        + Uri.encode(location.first + "," + location.second);
            } else if (wire.startsWith("C|")) {
                ChatContent contact = ChatContent.read(wire);
                message = contact.first + "\n" + contact.second;
            }
            ShareSheet.text(this, message, "Mesajı paylaş");
        } catch (IOException | IllegalArgumentException | SecurityException | android.content.ActivityNotFoundException error) {
            notice("Mesaj paylaşılamadı", "Mesajı açabilecek bir uygulama seç ve tekrar dene.");
        }
    }

    private void confirmDeleteMessage(String person, JSONObject item, int index) {
        new AlertDialog.Builder(this).setTitle("Mesajı sil")
                .setMessage("Mesaj bu telefondaki sohbetten silinecek.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Sil", (dialog, which) -> {
                    if (ChatHistory.remove(state, person, item, index)) {
                        String id = item.optString("id");
                        if ("F".equals(item.optString("content")) && ChatContent.uuid(id)) {
                            if (item.optBoolean("outgoing")) state.edit().remove(AttachmentTransfer.OUT + id).apply();
                            AttachmentFiles.clean(this, ChatAttachments.fileId(person, item));
                        }
                        updateChat(person);
                    }
                    else notice("Mesaj silinemedi", "Telefonun depolama alanını kontrol et.");
                }).show();
    }

    private void showChat(String person) {
        if (chatName(person).isEmpty()) return;
        GroupChat.Room group = GroupChat.get(state, person);
        activePerson = person;
        if (messageObserver.isChatVisible(person)) MessageService.markRead(state, person);
        LinearLayout main = new LinearLayout(this);
        main.setOrientation(LinearLayout.VERTICAL);
        main.setBackgroundColor(SURFACE);
        addCallLink(main);
        main.addView(chatHeader(person, group), new LinearLayout.LayoutParams(-1, dp(62)));

        TranscriptScroll scroll = new TranscriptScroll(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.setPadding(dp(14), dp(14), dp(14), 0);
        LinearLayout transcript = new LinearLayout(this);
        transcript.setOrientation(LinearLayout.VERTICAL);
        transcript.setGravity(Gravity.BOTTOM);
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
        if (group == null) {
            ImageButton attachments = chatIcon(R.drawable.ic_attachment, "Ekler", FOREST, Color.TRANSPARENT,
                    this::showAttachments);
            row.addView(attachments, new LinearLayout.LayoutParams(dp(45), dp(48)));
        }
        TextView status = text(chatConnectionStatus(), 12, MUTED);
        chatRelayStatus = status;
        status.setOnClickListener(view -> editRelay());
        status.setPadding(dp(7), 0, dp(7), 0);
        ImageButton send = chatIcon(R.drawable.ic_send_chat, "Gönder", FOREST, MINT, null);
        send.setOnClickListener(view -> {
            if (group == null) sendChat(person, composer, status);
            else sendGroup(group, composer, status, send);
        });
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
        redrawTranscript(person, transcript, true);
    }

    private void exitChat() {
        View window = getWindow().getDecorView();
        getSystemService(android.view.inputmethod.InputMethodManager.class)
                .hideSoftInputFromWindow(window.getWindowToken(), 0);
        showHome();
    }

    private View chatHeader(String person, GroupChat.Room group) {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPaddingRelative(dp(5), 0, dp(7), 0);
        header.setBackgroundColor(FOREST);
        ImageButton back = chatIcon(R.drawable.ic_chat_back, "Sohbetlere dön", Color.WHITE,
                Color.TRANSPARENT, this::exitChat);
        header.addView(back, new LinearLayout.LayoutParams(dp(45), dp(48)));
        TextView title = text(group == null ? contactName(person) : group.title(), 20, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        header.addView(title, new LinearLayout.LayoutParams(0, dp(48), 1));
        if (group != null) {
            ImageButton members = chatIcon(R.drawable.ic_attach_person, "Grup üyeleri", Color.WHITE,
                    Color.TRANSPARENT, () -> showGroupMembers(group));
            header.addView(members, new LinearLayout.LayoutParams(dp(45), dp(48)));
            return header;
        }
        callButton(header, person, R.drawable.ic_voice, "Sesli arama", false);
        callButton(header, person, R.drawable.ic_video_call, "Görüntülü arama", true);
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

    private void callButton(LinearLayout header, String person, int icon, String label, boolean video) {
        ImageButton button = chatIcon(icon, label, Color.WHITE, Color.TRANSPARENT, () -> {
            Calls.Call call = MessageService.currentCall();
            if (call == null) {
                if (!FirstRunPermissions.hasCallPermissions(this, video)) {
                    permissions.showOverview(false);
                    return;
                }
                String error = MessageService.dial(person, video);
                if (!error.isEmpty()) {
                    notice(label, error);
                    return;
                }
                call = MessageService.currentCall();
            }
            if (call != null) startActivity(CallActivity.intent(this, call.id, false));
        });
        header.addView(button, new LinearLayout.LayoutParams(dp(45), dp(48)));
    }

    private void showAttachments() {
        String person = activePerson;
        if (person == null) return;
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
                () -> attachments.pick(person, ChatAttachments.GALLERY));
        attachmentTile(first, sheet, "Kamera", R.drawable.ic_attach_camera, 0xFFF6E4EC,
                () -> attachments.pick(person, ChatAttachments.CAMERA));
        attachmentTile(first, sheet, "Konum", R.drawable.ic_attach_location, 0xFFDAF3E7,
                () -> attachments.locate(person));
        attachmentTile(second, sheet, "Kişi", R.drawable.ic_attach_person, 0xFFE1EDF9,
                () -> attachments.pick(person, ChatAttachments.CONTACT));
        attachmentTile(second, sheet, "Belge", R.drawable.ic_attach_document, 0xFFEAE3F6,
                () -> attachments.chooseDocument(person));
        attachmentTile(second, sheet, "Oyun", R.drawable.ic_attach_game, 0xFFF7EDD8,
                () -> attachments.showGames(person));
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
            status.setText(chatConnectionStatus());
            updateChat(person, true);
            MessageService.sendQueued();
        } catch (IOException error) {
            composer.setError(error.getMessage());
        } catch (GeneralSecurityException | JSONException | IllegalArgumentException error) {
            status.setText("Mesaj hazırlanamadı. Gerekirse yeniden davet et.");
        }
    }

    private void sendGroup(GroupChat.Room room, EditText composer, TextView status, View button) {
        String message = composer.getText().toString().trim();
        if (message.isEmpty()) return;
        if (!GroupChat.available(state, room.origin())) {
            status.setText("Grubun HTTPS aktarıcısına bağlan");
            return;
        }
        status.setText("Grup mesajı hazırlanıyor…");
        runGroupWork(button, () -> GroupChat.send(state, room, message), batch -> {
            if (message.equals(composer.getText().toString().trim())) composer.setText("");
            status.setText(chatConnectionStatus());
            updateChat(room.id(), true);
        }, status::setText);
    }

    private interface GroupWork {
        GroupChat.Batch prepare() throws IOException, JSONException, GeneralSecurityException;
    }

    private void runGroupWork(View button, GroupWork work, java.util.function.Consumer<GroupChat.Batch> success,
                              java.util.function.Consumer<String> failure) {
        button.setEnabled(false);
        new Thread(() -> {
            try {
                GroupChat.Batch batch = work.prepare();
                runOnUiThread(() -> {
                    try {
                        batch.save(state);
                        MessageService.sendQueued();
                        if (!isDestroyed()) success.accept(batch);
                    } catch (IOException | JSONException error) {
                        if (!isDestroyed()) failure.accept(error.getMessage());
                    } finally {
                        button.setEnabled(true);
                    }
                });
            } catch (IOException | JSONException | GeneralSecurityException | IllegalArgumentException error) {
                runOnUiThread(() -> {
                    button.setEnabled(true);
                    if (!isDestroyed()) failure.accept(error instanceof IOException && error.getMessage() != null
                            ? error.getMessage() : "Grup paketi hazırlanamadı.");
                });
            }
        }, "closecells-group").start();
    }

    private void updateChat(String person) {
        updateChat(person, false);
    }

    private void updateChat(String person, boolean showLatest) {
        if (!GroupChat.exists(state, person)) attachments.refreshGame(person);
        renderContacts();
        if (person.equals(activePerson) && activeTranscript != null) {
            redrawTranscript(person, activeTranscript, showLatest);
        }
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
        ShareSheet.file(this, InvitationFiles.create(this, payload, filename), InvitationFiles.MIME, title);
    }

    private void save(SharedPreferences.Editor editor) throws IOException {
        if (!editor.commit()) throw new IOException("Cihaza kayıt yapılamadı.");
    }

    private void showDownloadQr() {
        BitMatrix modules = DownloadQr.matrix();
        int size = modules.getWidth();
        int[] pixels = new int[size * size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                pixels[y * size + x] = modules.get(x, y) ? Color.BLACK : Color.WHITE;
            }
        }
        int edge = size * 8;
        Bitmap qr = Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888);
        ImageView image = new ImageView(this);
        image.setImageBitmap(Bitmap.createScaledBitmap(qr, edge, edge, false));
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setContentDescription("CloseCells GitHub indirme QR kodu");
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(dp(20), dp(12), dp(20), dp(8));
        content.addView(image, new LinearLayout.LayoutParams(-1, dp(216)));
        TextView caption = text("Başka bir Android telefonun kamerasıyla QR kodunu okut.", 15, TEXT);
        caption.setGravity(Gravity.CENTER);
        content.addView(caption, new LinearLayout.LayoutParams(-1, -2));
        new AlertDialog.Builder(this).setTitle("İndirme barkodu").setView(content)
                .setPositiveButton("GitHub’da aç", (dialog, which) -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(DownloadQr.URL)));
                    } catch (ActivityNotFoundException error) {
                        shareDownloadLink();
                    }
                })
                .setNeutralButton("Paylaş", (dialog, which) -> shareDownloadLink())
                .setNegativeButton("Kapat", null).show();
    }

    private void shareDownloadLink() {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, DownloadQr.URL);
        startActivity(Intent.createChooser(send, "CloseCells indirme bağlantısı"));
    }

    private ImageButton action(LinearLayout bar, int icon, String label, Runnable onClick) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        button.setColorFilter(Color.WHITE);
        button.setScaleType(ImageView.ScaleType.CENTER);
        button.setContentDescription(label);
        button.setTooltipText(label);
        button.setBackground(ripple(0xFF28554A, 14));
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(44), dp(44));
        size.setMarginStart(dp(7));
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
