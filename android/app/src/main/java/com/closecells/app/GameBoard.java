package com.closecells.app;

import java.util.ArrayList;
import java.util.List;

abstract class GameBoard {
    static final int FIRST = 1;
    static final int SECOND = -1;
    static final int DRAW = 2;
    static final int[][] ORTHOGONAL = {{-1, 0}, {0, 1}, {1, 0}, {0, -1}};
    static final int[][] DIRECTIONS = {
            {-1, 0}, {-1, 1}, {0, 1}, {1, 1}, {1, 0}, {1, -1}, {0, -1}, {-1, -1}
    };

    final char[] cells = new char[64];
    int turn = FIRST;
    int result;

    record Move(int from, int to, char promotion) {
        Move(int from, int to) { this(from, to, '-'); }

        String wire() { return from + "," + to + "," + promotion; }

        static Move read(String wire) {
            if (!wire.matches("(-1|[0-9]{1,2}),[0-9]{1,2},[-qrbn]")) return null;
            String[] fields = wire.split(",");
            int from = Integer.parseInt(fields[0]);
            int to = Integer.parseInt(fields[1]);
            return from < 64 && to < 64 ? new Move(from, to, fields[2].charAt(0)) : null;
        }
    }

    abstract List<Move> moves();
    abstract void play(Move move);

    boolean allows(Move move) { return moves().contains(move); }

    static int cell(int row, int column) {
        return row >= 0 && row < 8 && column >= 0 && column < 8 ? row * 8 + column : -1;
    }

    static int step(int index, int[] direction) {
        return cell(index / 8 + direction[0], index % 8 + direction[1]);
    }

    static int owner(char piece) {
        if (piece == 0) return 0;
        return Character.isUpperCase(piece) ? FIRST : SECOND;
    }

    static char piece(char lower, int side) {
        return side == FIRST ? Character.toUpperCase(lower) : lower;
    }
}

final class ReversiBoard extends GameBoard {
    ReversiBoard() {
        cells[27] = cells[36] = 'd';
        cells[28] = cells[35] = 'D';
    }

    private long flips(int index, int side) {
        if (cells[index] != 0) return 0;
        long captured = 0;
        for (int[] direction : DIRECTIONS) {
            long line = 0;
            int target = step(index, direction);
            while (target >= 0 && owner(cells[target]) == -side) {
                line |= 1L << target;
                target = step(target, direction);
            }
            if (target >= 0 && owner(cells[target]) == side) captured |= line;
        }
        return captured;
    }

    @Override List<Move> moves() {
        List<Move> legal = new ArrayList<>();
        if (result == 0) {
            for (int index = 0; index < cells.length; index++) {
                if (flips(index, turn) != 0) legal.add(new Move(-1, index));
            }
        }
        return legal;
    }

    @Override void play(Move move) {
        long captured = flips(move.to(), turn);
        char disk = piece('d', turn);
        cells[move.to()] = disk;
        while (captured != 0) {
            int index = Long.numberOfTrailingZeros(captured);
            cells[index] = disk;
            captured &= captured - 1;
        }
        turn = -turn;
        if (!moves().isEmpty()) return;
        turn = -turn;
        if (!moves().isEmpty()) return;
        int difference = count(FIRST) - count(SECOND);
        result = difference == 0 ? DRAW : Integer.signum(difference);
    }

    int count(int side) {
        int count = 0;
        for (char disk : cells) if (owner(disk) == side) count++;
        return count;
    }
}
