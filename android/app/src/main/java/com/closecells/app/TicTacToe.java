package com.closecells.app;

import android.content.SharedPreferences;
import java.io.IOException;

final class TicTacToe {
    private static final String PREFIX = "xox.";
    private static final int[][] LINES = {
            {0, 1, 2}, {3, 4, 5}, {6, 7, 8}, {0, 3, 6}, {1, 4, 7}, {2, 5, 8}, {0, 4, 8}, {2, 4, 6}
    };
    final boolean startedHere;
    final String moves;

    private TicTacToe(boolean startedHere, String moves) {
        this.startedHere = startedHere;
        this.moves = moves;
    }

    static boolean valid(String moves) {
        if (!moves.matches("[0-8]{0,9}")) return false;
        int used = 0;
        for (int i = 0; i < moves.length(); i++) {
            int cell = 1 << (moves.charAt(i) - '0');
            if ((used & cell) != 0 || winner(moves.substring(0, i)) != ' ') return false;
            used |= cell;
        }
        return true;
    }

    static char[] board(String moves) {
        char[] cells = {' ', ' ', ' ', ' ', ' ', ' ', ' ', ' ', ' '};
        for (int i = 0; i < moves.length(); i++) cells[moves.charAt(i) - '0'] = i % 2 == 0 ? 'X' : 'O';
        return cells;
    }

    static char winner(String moves) {
        char[] cells = board(moves);
        for (int[] line : LINES) {
            char first = cells[line[0]];
            if (first != ' ' && first == cells[line[1]] && first == cells[line[2]]) return first;
        }
        return ' ';
    }

    boolean canPlay() {
        return (moves.length() % 2 == 0) == startedHere && winner(moves) == ' ' && moves.length() < 9;
    }

    static TicTacToe read(SharedPreferences state, String peer, String game) {
        String saved = state.getString(PREFIX + peer + "." + game, "");
        return saved.isEmpty() ? null : new TicTacToe(saved.charAt(0) == 'X', saved.substring(1));
    }

    // The signed sender must own the next turn. Old packets can be acknowledged again.
    static boolean apply(SharedPreferences state, SharedPreferences.Editor editor, String peer,
                         ChatContent content, boolean outgoing) throws IOException {
        String key = PREFIX + peer + "." + content.first;
        TicTacToe current = read(state, peer, content.first);
        if (current == null) {
            if (content.second.length() > 1 || (outgoing && !content.second.isEmpty())) throw new IOException();
            editor.putString(key, (outgoing ? "X" : "O") + content.second);
            return true;
        }
        String next = content.second;
        if (current.moves.startsWith(next)) return false;
        if (!next.startsWith(current.moves) || next.length() != current.moves.length() + 1
                || current.canPlay() != outgoing || winner(current.moves) != ' ') throw new IOException();
        editor.putString(key, (current.startedHere ? "X" : "O") + next);
        return false;
    }
}
