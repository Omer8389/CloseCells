package com.closecells.app;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class ChatHistory {
    static final String PREFIX = "chat.";

    private ChatHistory() {}

    static JSONArray read(SharedPreferences state, String person) {
        try {
            return new JSONArray(state.getString(PREFIX + person, "[]"));
        } catch (JSONException error) {
            return new JSONArray();
        }
    }

    record Row(int originalIndex, JSONObject message) {}

    static List<Row> chronological(JSONArray messages) {
        List<Row> rows = new ArrayList<>();
        for (int index = 0; index < messages.length(); index++) {
            JSONObject message = messages.optJSONObject(index);
            if (message != null) rows.add(new Row(index, message));
        }
        rows.sort(Comparator.comparingLong(row -> Math.max(0, row.message().optLong("time"))));
        return rows;
    }

    static SharedPreferences.Editor append(SharedPreferences state, SharedPreferences.Editor editor, String person,
                                                String message, boolean outgoing, MessageLink link) throws JSONException {
        return append(state, editor, person, message, outgoing, link, null);
    }

    static SharedPreferences.Editor append(SharedPreferences state, SharedPreferences.Editor editor, String person,
                                            String message, boolean outgoing, MessageLink link, String content)
            throws JSONException {
        return append(state, editor, person, message, outgoing, link.id, link.createdAt, content, null);
    }

    static SharedPreferences.Editor append(SharedPreferences state, SharedPreferences.Editor editor, String person,
                                            String message, boolean outgoing, String id, long time,
                                            String content, String senderName) throws JSONException {
        JSONArray existing = read(state, person);
        JSONArray limited = new JSONArray();
        for (int i = Math.max(0, existing.length() - 49); i < existing.length(); i++) {
            limited.put(existing.get(i));
        }
        limited.put(new JSONObject().put("text", message).put("outgoing", outgoing)
                .put("id", id).put("time", time).put("delivered", !outgoing).put("content", content)
                .put("senderName", senderName));
        return editor.putString(PREFIX + person, limited.toString());
    }

    static SharedPreferences.Editor markDelivered(SharedPreferences state, SharedPreferences.Editor editor,
                                                   String person, String id, String transport) throws JSONException {
        JSONArray rows = read(state, person);
        for (int index = 0; index < rows.length(); index++) {
            JSONObject row = rows.optJSONObject(index);
            if (row != null && id.equals(row.optString("id"))) {
                row.put("delivered", true).put("deliveryPath", transport);
                return editor.putString(PREFIX + person, rows.toString());
            }
        }
        return editor;
    }

    static boolean remove(SharedPreferences state, String person, JSONObject selected, int originalIndex) {
        JSONArray existing = read(state, person);
        JSONArray kept = new JSONArray();
        String id = selected.optString("id");
        boolean found = false;
        for (int index = 0; index < existing.length(); index++) {
            JSONObject row = existing.optJSONObject(index);
            if (row == null) continue;
            boolean match = !id.isEmpty() ? id.equals(row.optString("id"))
                    : index == originalIndex && selected.toString().equals(row.toString());
            if (match) found = true;
            else kept.put(row);
        }
        if (!found) return true;
        SharedPreferences.Editor editor = state.edit().putString(PREFIX + person, kept.toString());
        if (selected.optBoolean("outgoing") && !id.isEmpty()) editor.remove(MessageService.OUTBOX + id);
        return editor.commit();
    }
}
