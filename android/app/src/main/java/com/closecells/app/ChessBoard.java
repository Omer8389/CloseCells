package com.closecells.app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class ChessBoard extends GameBoard {
    private static final int[][] KNIGHT = {
            {-2,-1}, {-2,1}, {-1,-2}, {-1,2}, {1,-2}, {1,2}, {2,-1}, {2,1}
    };
    private static final char[] PROMOTIONS = {'q', 'r', 'b', 'n'};
    private final Map<String, Integer> repetitions = new HashMap<>();
    private int castling = 15;
    private int enPassant = -1;
    private int quietMoves;

    ChessBoard() {
        "rnbqkbnrpppppppp".getChars(0, 16, cells, 0);
        "PPPPPPPPRNBQKBNR".getChars(0, 16, cells, 48);
        rememberPosition();
    }

    @Override List<Move> moves() {
        List<Move> legal = new ArrayList<>();
        if (result != 0) return legal;
        for (int from = 0; from < 64; from++) {
            if (owner(cells[from]) != turn) continue;
            for (int to = 0; to < 64; to++) {
                if (!legal(from, to)) continue;
                if (Character.toLowerCase(cells[from]) == 'p' && (to < 8 || to >= 56)) {
                    for (char promotion : PROMOTIONS) legal.add(new Move(from, to, promotion));
                } else legal.add(new Move(from, to));
            }
        }
        return legal;
    }

    @Override boolean allows(Move move) {
        int from = move.from();
        int to = move.to();
        if (result != 0 || from < 0 || owner(cells[from]) != turn || !legal(from, to)) return false;
        boolean promotion = Character.toLowerCase(cells[from]) == 'p' && (to < 8 || to >= 56);
        return promotion ? "qrbn".indexOf(move.promotion()) >= 0 : move.promotion() == '-';
    }

    private boolean hasMove() {
        for (int from = 0; from < 64; from++) {
            if (owner(cells[from]) != turn) continue;
            for (int to = 0; to < 64; to++) if (legal(from, to)) return true;
        }
        return false;
    }

    private boolean legal(int from, int to) {
        if (from == to || owner(cells[to]) == turn || Character.toLowerCase(cells[to]) == 'k') return false;
        char role = Character.toLowerCase(cells[from]);
        boolean castle = role == 'k' && from / 8 == to / 8 && Math.abs(from - to) == 2;
        if (castle ? !canCastle(from, to) : !geometry(cells, from, to, false)) return false;
        char[] next = cells.clone();
        relocate(next, new Move(from, to));
        return !inCheck(next, turn);
    }

    private boolean canCastle(int from, int to) {
        int home = turn == FIRST ? 60 : 4;
        if (from != home || cells[to] != 0 || inCheck(cells, turn)) return false;
        int direction = Integer.signum(to - from);
        int rook = home + (direction > 0 ? 3 : -4);
        if ((castling & rookRight(rook)) == 0 || cells[rook] != piece('r', turn)
                || !clearPath(cells, from, rook)) return false;
        char[] middle = cells.clone();
        middle[from + direction] = middle[from];
        middle[from] = 0;
        return !inCheck(middle, turn);
    }

    private boolean geometry(char[] board, int from, int to, boolean attack) {
        int row = to / 8 - from / 8;
        int column = to % 8 - from % 8;
        int vertical = Math.abs(row);
        int horizontal = Math.abs(column);
        switch (Character.toLowerCase(board[from])) {
            case 'p':
                int side = owner(board[from]);
                if (horizontal == 1) {
                    return row == -side && (attack || board[to] != 0 || to == enPassant);
                }
                if (attack || column != 0 || board[to] != 0) return false;
                return row == -side || (row == -2 * side && from / 8 == (side == FIRST ? 6 : 1)
                        && board[from - 8 * side] == 0);
            case 'n': return (vertical == 2 && horizontal == 1) || (vertical == 1 && horizontal == 2);
            case 'k': return Math.max(vertical, horizontal) == 1;
            case 'b': return vertical == horizontal && clearPath(board, from, to);
            case 'r': return (vertical == 0 || horizontal == 0) && clearPath(board, from, to);
            case 'q': return (vertical == horizontal || vertical == 0 || horizontal == 0) && clearPath(board, from, to);
            default: return false;
        }
    }

    private static boolean clearPath(char[] board, int from, int to) {
        int step = 8 * Integer.compare(to / 8, from / 8) + Integer.compare(to % 8, from % 8);
        for (int current = from + step; current != to; current += step) {
            if (board[current] != 0) return false;
        }
        return true;
    }

    private boolean inCheck(char[] board, int side) {
        int king = 0;
        while (king < 64 && board[king] != piece('k', side)) king++;
        if (king == 64) return true;
        for (int from = 0; from < 64; from++) {
            if (owner(board[from]) == -side && geometry(board, from, king, true)) return true;
        }
        return false;
    }

    boolean checked() { return inCheck(cells, turn); }

    private void relocate(char[] board, Move move) {
        int from = move.from();
        int to = move.to();
        char moving = board[from];
        char role = Character.toLowerCase(moving);
        if (role == 'p' && to == enPassant && board[to] == 0 && from % 8 != to % 8) {
            board[to + turn * 8] = 0;
        }
        if (role == 'k' && Math.abs(from - to) == 2) {
            int direction = Integer.signum(to - from);
            int rook = from + (direction > 0 ? 3 : -4);
            board[from + direction] = board[rook];
            board[rook] = 0;
        }
        board[from] = 0;
        board[to] = move.promotion() == '-' ? moving : piece(move.promotion(), turn);
    }

    private static int rookRight(int square) {
        return switch (square) {
            case 63 -> 1;
            case 56 -> 2;
            case 7 -> 4;
            case 0 -> 8;
            default -> 0;
        };
    }

    @Override void play(Move move) {
        int from = move.from();
        int to = move.to();
        char role = Character.toLowerCase(cells[from]);
        quietMoves = role == 'p' || cells[to] != 0 ? 0 : quietMoves + 1;
        if (role == 'k') castling &= turn == FIRST ? 12 : 3;
        if (role == 'r') castling &= ~rookRight(from);
        if (Character.toLowerCase(cells[to]) == 'r') castling &= ~rookRight(to);
        relocate(cells, move);
        enPassant = role == 'p' && Math.abs(to - from) == 16 ? (to + from) / 2 : -1;
        turn = -turn;
        int repeated = rememberPosition();
        if (!hasMove()) result = checked() ? -turn : DRAW;
        else if (deadPosition() || quietMoves >= 100 || repeated >= 3) result = DRAW;
    }

    private int rememberPosition() {
        int target = -1;
        if (enPassant >= 0) {
            int row = enPassant / 8 + turn;
            for (int offset : new int[]{-1, 1}) {
                int from = cell(row, enPassant % 8 + offset);
                if (from >= 0 && cells[from] == piece('p', turn) && legal(from, enPassant)) target = enPassant;
            }
        }
        String key = new String(cells) + ":" + turn + ":" + castling + ":" + target;
        int count = repetitions.getOrDefault(key, 0) + 1;
        repetitions.put(key, count);
        return count;
    }

    private boolean deadPosition() {
        int bishops = 0;
        int knights = 0;
        int colors = 0;
        for (int index = 0; index < 64; index++) {
            switch (Character.toLowerCase(cells[index])) {
                case 0, 'k': break;
                case 'b':
                    bishops++;
                    colors |= 1 << ((index / 8 + index % 8) % 2);
                    break;
                case 'n': knights++; break;
                default: return false;
            }
        }
        return bishops + knights <= 1 || (knights == 0 && colors != 3);
    }
}
