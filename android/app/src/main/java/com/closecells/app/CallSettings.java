package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.webrtc.PeerConnection;

final class CallSettings {
    private static final String URL = "call.turn.url";
    private static final String USER = "call.turn.user";
    private static final String PASSWORD = "call.turn.password";

    static PeerConnection.IceServer server(SharedPreferences state) {
        String url = state.getString(URL, "");
        if (url.isEmpty()) return null;
        return PeerConnection.IceServer.builder(url).setUsername(state.getString(USER, ""))
                .setPassword(state.getString(PASSWORD, "")).createIceServer();
    }

    static void show(Activity activity, SharedPreferences state) {
        LinearLayout fields = new LinearLayout(activity);
        fields.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(20 * activity.getResources().getDisplayMetrics().density);
        fields.setPadding(padding, 0, padding, 0);
        TextView explanation = new TextView(activity);
        explanation.setText("Doğrudan medya bağlantısı kurulamayan ağlarda kendi TURN sunucunu kullanabilirsin.");
        fields.addView(explanation);
        EditText url = field(activity, fields, "TURN adresi", state.getString(URL, ""),
                InputType.TYPE_TEXT_VARIATION_URI);
        EditText user = field(activity, fields, "TURN kullanıcı adı", state.getString(USER, ""), 0);
        EditText password = field(activity, fields, "TURN parolası", state.getString(PASSWORD, ""),
                InputType.TYPE_TEXT_VARIATION_PASSWORD);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(fields);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("Arama bağlantısı")
                .setView(scroll).setNegativeButton("Kapat", null)
                .setNeutralButton("TURN ayarını kaldır", (d, w) ->
                        state.edit().remove(URL).remove(USER).remove(PASSWORD).apply())
                .setPositiveButton("Kaydet", null).create();
        dialog.setOnShowListener(unused -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String address = url.getText().toString().trim();
            if (!address.matches("turns?:(?:[A-Za-z0-9.-]+|\\[[0-9A-Fa-f:]+\\])(?::[0-9]{1,5})?(?:\\?transport=(?:udp|tcp))?")) {
                url.setError("turn: veya turns: ile başlayan bir sunucu adresi gir.");
                return;
            }
            String username = user.getText().toString().trim();
            if (username.isEmpty()) {
                user.setError("TURN kullanıcı adını gir.");
                return;
            }
            String secret = password.getText().toString();
            if (secret.isEmpty()) {
                password.setError("TURN parolasını gir.");
                return;
            }
            state.edit().putString(URL, address).putString(USER, username).putString(PASSWORD, secret).apply();
            dialog.dismiss();
        }));
        dialog.show();
    }

    private static EditText field(Activity activity, LinearLayout fields, String label, String value, int variation) {
        EditText field = new EditText(activity);
        field.setSingleLine();
        field.setInputType(InputType.TYPE_CLASS_TEXT | variation);
        field.setHint(label);
        field.setText(value);
        fields.addView(field, new LinearLayout.LayoutParams(-1, -2));
        return field;
    }
}
