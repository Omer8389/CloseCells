package com.closecells.app;

import java.io.IOException;
import java.util.Arrays;

final class GameMatch {
    final GameEvent.Kind kind;
    final int local;
    final GameBoard board;
    private final int[][] shots;
    private final int[] hits = new int[2];
    final StringBuilder history = new StringBuilder();
    char invitation = 'I';
    private boolean ended;
    int sequence;
    private int ready;
    private int fleetTurn = GameBoard.FIRST;
    private int fleetWinner;
    int pendingShot = -1;

    GameMatch(GameEvent.Kind kind, boolean host) {
        this.kind = kind;
        local = host ? GameBoard.FIRST : GameBoard.SECOND;
        board = switch (kind) {
            case CHESS -> new ChessBoard();
            case DRAUGHTS -> new DraughtsBoard();
            case REVERSI -> new ReversiBoard();
            case FLEET -> null;
        };
        shots = board == null ? new int[2][FleetBoard.AREA] : null;
        if (shots != null) for (int[] grid : shots) Arrays.fill(grid, FleetBoard.UNKNOWN);
    }

    static GameMatch restore(GameEvent.Kind kind, boolean host, String history) throws IOException {
        GameMatch match = new GameMatch(kind, host);
        if (history.isEmpty()) return match;
        for (String entry : history.split(";")) {
            int actor = entry.charAt(0) == '+' ? GameBoard.FIRST : GameBoard.SECOND;
            match.apply(actor, entry.charAt(1), entry.substring(2));
        }
        return match;
    }

    boolean accepted() { return invitation == 'A'; }
    boolean ended() { return ended; }
    boolean awaitsLocalDecision() {
        return local == GameBoard.SECOND && invitation == 'I' && !ended;
    }
    boolean canEnd() { return !ended && invitation != 'D' && result() == 0; }

    void end() {
        if (ended) return;
        ended = true;
        history.append("+X;");
    }
    boolean settingFleet() { return board == null && ready < 2; }
    boolean fleetLocked() { return ready > index(local); }
    boolean canReady() { return !ended && accepted() && settingFleet() && ready == index(local); }
    int result() { return board == null ? fleetWinner : board.result; }
    int turn() { return board == null ? fleetTurn : board.turn; }
    boolean canPlay() { return !ended && accepted() && !settingFleet() && result() == 0 && turn() == local && pendingShot < 0; }
    int[] firedBy(int player) { return shots[index(player)]; }

    void apply(int actor, char action, String value) throws IOException {
        if (action == 'X') {
            end();
            return;
        }
        if (ended) throw new IOException("Oyun sonlandırıldı.");
        if (invitation == 'I' && actor == GameBoard.SECOND && (action == 'A' || action == 'D')) {
            invitation = action;
        } else if (!accepted() || result() != 0) {
            throw new IOException("Oyun etkin değil.");
        } else if (board != null) {
            GameBoard.Move move = GameBoard.Move.read(value);
            if (action != 'M' || actor != turn() || move == null || !board.allows(move)) {
                throw new IOException("Bu hamle yapılamaz.");
            }
            board.play(move);
        } else {
            playFleet(actor, action, value);
        }
        history.append(actor == GameBoard.FIRST ? '+' : '-').append(action).append(value).append(';');
        sequence++;
    }

    private void playFleet(int actor, char action, String value) throws IOException {
        if (settingFleet()) {
            if (action != 'R' || ready != index(actor)) throw new IOException("Filo sırası karşı tarafta.");
            ready++;
            return;
        }
        if (action == 'F' && actor == fleetTurn && pendingShot < 0) {
            int target = Integer.parseInt(value);
            if (firedBy(actor)[target] != FleetBoard.UNKNOWN) throw new IOException("Bu kareye ateş edildi.");
            pendingShot = target;
            return;
        }
        if (action == 'H' && actor == -fleetTurn && pendingShot >= 0) {
            int result = Integer.parseInt(value);
            firedBy(fleetTurn)[pendingShot] = result;
            pendingShot = -1;
            if (result != FleetBoard.WATER && ++hits[index(fleetTurn)] == FleetBoard.OCCUPIED) {
                fleetWinner = fleetTurn;
            } else {
                fleetTurn = -fleetTurn;
            }
            return;
        }
        throw new IOException("Bu atış yapılamaz.");
    }

    private static int index(int side) { return side == GameBoard.FIRST ? 0 : 1; }
}
