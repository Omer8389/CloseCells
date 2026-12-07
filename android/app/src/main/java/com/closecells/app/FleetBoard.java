package com.closecells.app;

import java.util.Arrays;
import java.util.Random;

final class FleetBoard {
    static final int SIZE = 10;
    static final int AREA = SIZE * SIZE;
    static final int OCCUPIED = 17;
    static final int[] LENGTHS = {5, 4, 3, 3, 2};
    static final int WATER = 0;
    static final int HIT = 1;
    static final int SUNK = 2;
    static final int UNKNOWN = -1;

    private final char[] cells = new char[AREA];

    FleetBoard() { Arrays.fill(cells, '0'); }

    static FleetBoard read(String saved) {
        FleetBoard fleet = new FleetBoard();
        if (saved.length() == AREA && saved.matches("[0-5]+")) saved.getChars(0, AREA, fleet.cells, 0);
        return fleet;
    }

    String encode() { return new String(cells); }
    boolean ship(int square) { return cells[square] != '0'; }

    int placed() {
        int last = 0;
        for (char cell : cells) last = Math.max(last, cell - '0');
        return last;
    }

    boolean place(int start, boolean vertical) {
        int placed = placed();
        if (placed == LENGTHS.length || start < 0 || start >= AREA) return false;
        int length = LENGTHS[placed];
        if ((vertical ? start / SIZE : start % SIZE) + length > SIZE) return false;
        int step = vertical ? SIZE : 1;
        for (int index = 0; index < length; index++) {
            if (ship(start + index * step)) return false;
        }
        for (int index = 0; index < length; index++) {
            cells[start + index * step] = (char) ('1' + placed);
        }
        return true;
    }

    static FleetBoard shuffled(Random random) {
        while (true) {
            FleetBoard fleet = new FleetBoard();
            for (int attempts = 0; attempts < 250 && fleet.placed() < LENGTHS.length; attempts++) {
                fleet.place(random.nextInt(AREA), random.nextBoolean());
            }
            if (fleet.placed() == LENGTHS.length) return fleet;
        }
    }

    int resultAt(int square, int[] previous) {
        if (!ship(square)) return WATER;
        char ship = cells[square];
        for (int index = 0; index < AREA; index++) {
            if (index != square && cells[index] == ship && previous[index] == UNKNOWN) return HIT;
        }
        return SUNK;
    }
}
