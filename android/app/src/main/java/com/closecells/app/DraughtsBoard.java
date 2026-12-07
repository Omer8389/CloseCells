package com.closecells.app;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class DraughtsBoard extends GameBoard {
    private int continuing = -1;
    private int lastDirection = -1;

    private record Jump(int from, int to, int taken, int direction) {
        Move move() { return new Move(from, to); }
    }

    DraughtsBoard() {
        Arrays.fill(cells, 8, 24, 'm');
        Arrays.fill(cells, 40, 56, 'M');
    }

    @Override List<Move> moves() {
        List<Move> legal = new ArrayList<>();
        if (result != 0) return legal;
        int most = 0;
        int start = continuing < 0 ? 0 : continuing;
        int end = continuing < 0 ? 64 : continuing + 1;
        for (int from = start; from < end; from++) {
            if (owner(cells[from]) != turn) continue;
            for (Jump jump : jumps(cells, from, lastDirection)) {
                int length = captureLength(cells, jump);
                if (length < most) continue;
                if (length > most) legal.clear();
                most = length;
                legal.add(jump.move());
            }
        }
        if (most != 0 || continuing >= 0) return legal;
        for (int from = 0; from < 64; from++) {
            if (owner(cells[from]) != turn) continue;
            boolean king = Character.toLowerCase(cells[from]) == 'd';
            for (int index = 0; index < 4; index++) {
                if (!king && backward(index)) continue;
                int[] direction = ORTHOGONAL[index];
                int to = step(from, direction);
                while (to >= 0 && cells[to] == 0) {
                    legal.add(new Move(from, to));
                    if (!king) break;
                    to = step(to, direction);
                }
            }
        }
        return legal;
    }

    private boolean backward(int direction) { return direction == (turn == FIRST ? 2 : 0); }

    private List<Jump> jumps(char[] board, int from, int prior) {
        List<Jump> jumps = new ArrayList<>();
        boolean king = Character.toLowerCase(board[from]) == 'd';
        for (int index = 0; index < 4; index++) {
            if (prior != -1 && index == (prior + 2) % 4) continue;
            if (!king && backward(index)) continue;
            int[] direction = ORTHOGONAL[index];
            int target = step(from, direction);
            if (king) {
                while (target >= 0 && board[target] == 0) target = step(target, direction);
            }
            if (target < 0 || owner(board[target]) != -turn) continue;
            int to = step(target, direction);
            while (to >= 0 && board[to] == 0) {
                jumps.add(new Jump(from, to, target, index));
                if (!king) break;
                to = step(to, direction);
            }
        }
        return jumps;
    }

    private int captureLength(char[] board, Jump jump) {
        char moving = board[jump.from];
        char taken = board[jump.taken];
        board[jump.from] = board[jump.taken] = 0;
        board[jump.to] = moving;
        int remaining = 0;
        for (Jump next : jumps(board, jump.to, jump.direction)) {
            remaining = Math.max(remaining, captureLength(board, next));
        }
        board[jump.to] = 0;
        board[jump.from] = moving;
        board[jump.taken] = taken;
        return 1 + remaining;
    }

    @Override void play(Move move) {
        int from = move.from();
        int to = move.to();
        Jump capture = null;
        for (Jump jump : jumps(cells, from, lastDirection)) {
            if (jump.to == to) { capture = jump; break; }
        }
        cells[to] = cells[from];
        cells[from] = 0;
        if (capture != null) {
            cells[capture.taken] = 0;
            lastDirection = capture.direction;
            continuing = to;
            if (!jumps(cells, to, lastDirection).isEmpty()) return;
        }
        continuing = lastDirection = -1;
        if (to / 8 == (turn == FIRST ? 0 : 7)) cells[to] = piece('d', turn);
        turn = -turn;
        if (moves().isEmpty()) {
            result = -turn;
        } else if (count(FIRST) == 1 && count(SECOND) == 1) {
            result = DRAW;
        }
    }

    private int count(int side) {
        int count = 0;
        for (char piece : cells) if (owner(piece) == side) count++;
        return count;
    }
}
