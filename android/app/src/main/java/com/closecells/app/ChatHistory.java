package com.closecells.app;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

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

    static SharedPreferences.Editor append(SharedPreferences state, SharedPreferences.Editor editor, String person,
                                                String message, boolean outgoing) throws JSONException {
        JSONArray existing = read(state, person);
        JSONArray limited = new JSONArray();
        for (int i = Math.max(0, existing.length() - 49); i < existing.length(); i++) {
            limited.put(existing.get(i));
        }
        limited.put(new JSONObject().put("text", message).put("outgoing", outgoing));
        return editor.putString(PREFIX + person, limited.toString());
    }


}
