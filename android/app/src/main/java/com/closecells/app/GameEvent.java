package com.closecells.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

record GameEvent(String id, Kind kind, char action, int sequence, String value) {
    static final int CHAT_BYTES = 80;

    enum Kind {
        CHESS("Satranç"), DRAUGHTS("Dama"), FLEET("Amiral Battı 2"), REVERSI("Moli Reversi");

        final String title;

        Kind(String title) { this.title = title; }
    }

    String wire() { return "B|" + id + "|" + kind.name() + "|" + action + "|" + sequence + "|" + value; }

    static GameEvent read(String wire) throws IOException {
        if (wire.length() > MessageLink.MAX_BYTES) throw new IOException("Oyun paketi çok büyük.");
        String[] fields = wire.split("\\|", -1);
        if (fields.length != 6 || !fields[0].equals("B") || !ChatContent.uuid(fields[1])
                || !fields[3].matches("[IADMFRHTX]") || !fields[4].matches("[0-9]{1,6}")) {
            throw new IOException("Oyun paketi geçersiz.");
        }
        try {
            GameEvent event = new GameEvent(fields[1], Kind.valueOf(fields[2]), fields[3].charAt(0),
                    Integer.parseInt(fields[4]), fields[5]);
            if (event.valid()) return event;
        } catch (IllegalArgumentException invalid) {
            throw new IOException("Oyun paketi geçersiz.", invalid);
        }
        throw new IOException("Oyun hamlesi geçersiz.");
    }

    private boolean valid() {
        return switch (action) {
            case 'I', 'X' -> sequence == 0 && value.isEmpty();
            case 'A', 'D', 'R' -> value.isEmpty();
            case 'M' -> kind != Kind.FLEET && GameBoard.Move.read(value) != null;
            case 'F' -> kind == Kind.FLEET && value.matches("[0-9]{1,2}");
            case 'H' -> kind == Kind.FLEET && value.matches("[012]");
            case 'T' -> sequence == 0 && value.matches("[A-Za-z0-9_-]+")
                    && chat().getBytes(StandardCharsets.UTF_8).length <= CHAT_BYTES && !chat().trim().isEmpty();
            default -> false;
        };
    }

    String chat() { return new String(Base64.getUrlDecoder().decode(value), StandardCharsets.UTF_8); }
}
