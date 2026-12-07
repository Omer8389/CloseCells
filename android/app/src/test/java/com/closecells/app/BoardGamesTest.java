package com.closecells.app;

import android.content.SharedPreferences;

import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.Assert.*;

public final class BoardGamesTest {
    private static final int FIRST = GameBoard.FIRST;
    private static final int SECOND = GameBoard.SECOND;

    @Test public void chessRejectsIllegalMovesAndRecognizesCheckmate() throws Exception {
        GameMatch chess = accepted(GameEvent.Kind.CHESS);
        assertEquals(20, chess.board.moves().size());
        assertThrows(IOException.class, () -> chess.apply(SECOND, 'M', "12,28,-"));
        assertThrows(IOException.class, () -> chess.apply(FIRST, 'M', "53,29,-"));
        chess.apply(FIRST, 'M', move("f2", "f3"));
        chess.apply(SECOND, 'M', move("e7", "e5"));
        chess.apply(FIRST, 'M', move("g2", "g4"));
        chess.apply(SECOND, 'M', move("d8", "h4"));
        assertEquals(SECOND, chess.result());
        assertFalse(chess.canPlay());
        GameMatch other = GameMatch.restore(chess.kind, false, chess.history.toString());
        assertEquals(chess.sequence, other.sequence);
        assertEquals(SECOND, other.result());
        assertArrayEquals(chess.board.cells, other.board.cells);
    }

    @Test public void chessHandlesEnPassantCastlingAndUnderpromotion() throws Exception {
        GameMatch chess = accepted(GameEvent.Kind.CHESS);
        chess.apply(FIRST, 'M', move("e2", "e4"));
        chess.apply(SECOND, 'M', move("a7", "a6"));
        chess.apply(FIRST, 'M', move("e4", "e5"));
        chess.apply(SECOND, 'M', move("d7", "d5"));
        chess.apply(FIRST, 'M', move("e5", "d6"));
        assertEquals(0, chess.board.cells[cell("d5")]);
        assertEquals('P', chess.board.cells[cell("d6")]);

        GameMatch castle = accepted(GameEvent.Kind.CHESS);
        castle.apply(FIRST, 'M', move("e2", "e4"));
        castle.apply(SECOND, 'M', move("a7", "a6"));
        castle.apply(FIRST, 'M', move("g1", "f3"));
        castle.apply(SECOND, 'M', move("a6", "a5"));
        castle.apply(FIRST, 'M', move("f1", "e2"));
        castle.apply(SECOND, 'M', move("b7", "b6"));
        castle.apply(FIRST, 'M', move("e1", "g1"));
        assertEquals('K', castle.board.cells[cell("g1")]);
        assertEquals('R', castle.board.cells[cell("f1")]);

        ChessBoard promotion = new ChessBoard();
        Arrays.fill(promotion.cells, (char) 0);
        promotion.cells[cell("g1")] = 'K';
        promotion.cells[cell("g8")] = 'k';
        promotion.cells[cell("a7")] = 'P';
        GameBoard.Move knight = new GameBoard.Move(cell("a7"), cell("a8"), 'n');
        assertTrue(promotion.allows(knight));
        assertFalse(promotion.allows(new GameBoard.Move(cell("a7"), cell("a8"))));
        promotion.play(knight);
        assertEquals('N', promotion.cells[cell("a8")]);
        assertEquals(GameBoard.DRAW, promotion.result);
    }

    @Test public void turkishDraughtsForcesLongestCaptureAndKeepsTurnDuringChain() throws Exception {
        GameMatch game = accepted(GameEvent.Kind.DRAUGHTS);
        assertEquals(8, game.board.moves().size());
        Arrays.fill(game.board.cells, (char) 0);
        game.board.cells[42] = game.board.cells[45] = 'M';
        for (int square : new int[]{34, 27, 37, 10}) game.board.cells[square] = 'm';
        assertThrows(IOException.class, () -> game.apply(FIRST, 'M', "45,29,-"));
        game.apply(FIRST, 'M', "42,26,-");
        assertEquals(FIRST, game.turn());
        assertEquals(0, game.board.cells[34]);
        game.apply(FIRST, 'M', "26,28,-");
        assertEquals(SECOND, game.turn());
        assertEquals('M', game.board.cells[28]);
        assertEquals(0, game.board.cells[27]);
    }

    @Test public void reversiFlipsScoresAndReplaysAnEntireMatch() throws Exception {
        GameMatch game = accepted(GameEvent.Kind.REVERSI);
        assertEquals(4, game.board.moves().size());
        game.apply(FIRST, 'M', "-1,19,-");
        ReversiBoard board = (ReversiBoard) game.board;
        assertEquals(4, board.count(FIRST));
        assertEquals(1, board.count(SECOND));
        Random random = new Random(29);
        for (int index = 0; index < 59 && game.result() == 0; index++) {
            var options = board.moves();
            assertFalse(options.isEmpty());
            game.apply(game.turn(), 'M', options.get(random.nextInt(options.size())).wire());
        }
        assertNotEquals(0, game.result());
        GameMatch other = GameMatch.restore(game.kind, false, game.history.toString());
        assertEquals(game.result(), other.result());
        assertArrayEquals(board.cells, other.board.cells);
    }

    @Test public void battleshipUsesPrivateFleetsAndEndsWhenAllShipsAreHit() throws Exception {
        GameMatch game = accepted(GameEvent.Kind.FLEET);
        FleetBoard mine = FleetBoard.shuffled(new Random(8));
        FleetBoard theirs = FleetBoard.shuffled(new Random(21));
        assertEquals(5, mine.placed());
        assertEquals(5, theirs.placed());
        assertEquals(mine.encode(), FleetBoard.read(mine.encode()).encode());
        assertThrows(IOException.class, () -> game.apply(SECOND, 'R', ""));
        game.apply(FIRST, 'R', "");
        game.apply(SECOND, 'R', "");
        int nextMiss = 0;
        for (int target = 0; target < FleetBoard.AREA; target++) {
            if (!theirs.ship(target)) continue;
            game.apply(FIRST, 'F', Integer.toString(target));
            assertFalse(game.canPlay());
            int hit = theirs.resultAt(target, game.firedBy(FIRST));
            game.apply(SECOND, 'H', Integer.toString(hit));
            if (game.result() != 0) break;
            while (mine.ship(nextMiss)) nextMiss++;
            game.apply(SECOND, 'F', Integer.toString(nextMiss++));
            game.apply(FIRST, 'H', "0");
        }
        assertEquals(FIRST, game.result());
        assertEquals(-1, game.pendingShot);
        assertFalse(game.history.toString().contains(mine.encode()));
        assertFalse(game.history.toString().contains(theirs.encode()));
        GameMatch other = GameMatch.restore(game.kind, false, game.history.toString());
        assertEquals(game.result(), other.result());
        assertArrayEquals(game.firedBy(FIRST), other.firedBy(FIRST));
    }

    @Test public void pendingActionsAreRetriedAndBothGameViewsReachSameState() throws Exception {
        SharedPreferences sender = preferences();
        SharedPreferences recipient = preferences();
        String id = UUID.randomUUID().toString();
        GameEvent.Kind kind = GameEvent.Kind.CHESS;
        GameEvent invite = new GameEvent(id, kind, 'I', 0, "");
        GameEvent accept = new GameEvent(id, kind, 'A', 0, "");
        GameEvent move = new GameEvent(id, kind, 'M', 1, move("e2", "e4"));
        assertTrue(apply(sender, invite, true));
        assertTrue(apply(recipient, invite, false));
        assertThrows(GameStore.AwaitingPrevious.class, () -> apply(recipient, move, false));
        assertFalse(apply(recipient, accept, true));
        assertFalse(apply(sender, accept, false));
        assertFalse(apply(sender, move, true));
        assertFalse(apply(recipient, move, false));
        assertFalse(apply(recipient, move, false));

        GameMatch left = GameStore.read(sender, "peer", id);
        GameMatch right = GameStore.read(recipient, "peer", id);
        assertEquals(left.sequence, right.sequence);
        assertEquals(SECOND, right.turn());
        assertArrayEquals(left.board.cells, right.board.cells);
        assertEquals(id, GameStore.games(sender, "peer").get(0).id());

        String message = "Merhaba, rakibim!";
        GameEvent chat = new GameEvent(id, kind, 'T', 0,
                ChatContent.encode(message.getBytes(StandardCharsets.UTF_8)));
        apply(sender, chat, true);
        apply(recipient, chat, false);
        assertEquals(new GameStore.Chat(true, message, 60_100L), GameStore.chats(sender, "peer", id, 100L).get(0));
        assertEquals(new GameStore.Chat(false, message, 60_100L), GameStore.chats(recipient, "peer", id, 100L).get(0));
    }

    @Test public void onlyUnansweredIncomingInvitesAppearOnHome() throws Exception {
        SharedPreferences state = preferences();
        state.edit().putString("contact.peer", "Ömer").commit();
        GameEvent.Kind kind = GameEvent.Kind.CHESS;
        String accepted = UUID.randomUUID().toString();
        String declined = UUID.randomUUID().toString();
        String withdrawn = UUID.randomUUID().toString();
        String sent = UUID.randomUUID().toString();
        apply(state, new GameEvent(accepted, kind, 'I', 0, ""), false, 100, 100);
        apply(state, new GameEvent(declined, kind, 'I', 0, ""), false, 101, 101);
        apply(state, new GameEvent(withdrawn, kind, 'I', 0, ""), false, 102, 102);
        apply(state, new GameEvent(sent, kind, 'I', 0, ""), true, 103, 103);

        var home = GameStore.pendingInvites(state.getAll());
        assertEquals(3, home.size());
        assertEquals(withdrawn, home.get(0).id());
        assertEquals(declined, home.get(1).id());
        assertEquals(accepted, home.get(2).id());
        assertTrue(GameStore.read(state, "peer", accepted).awaitsLocalDecision());
        assertFalse(GameStore.read(state, "peer", sent).awaitsLocalDecision());

        apply(state, new GameEvent(accepted, kind, 'A', 0, ""), true);
        assertTrue(GameStore.read(state, "peer", accepted).accepted());
        assertFalse(GameStore.read(state, "peer", accepted).awaitsLocalDecision());
        assertEquals(2, GameStore.pendingInvites(state.getAll()).size());
        apply(state, new GameEvent(declined, kind, 'D', 0, ""), true);
        assertEquals(1, GameStore.pendingInvites(state.getAll()).size());
        apply(state, new GameEvent(withdrawn, kind, 'X', 0, ""), false);
        assertTrue(GameStore.pendingInvites(state.getAll()).isEmpty());
    }

    @Test public void gameChatFitsSignedEncryptedFramesInAllFourGames() throws Exception {
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair sender = ec.generateKeyPair();
        String recipient = PairingLink.fingerprint(ec.generateKeyPair().getPublic());
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        KeyPair keys = rsa.generateKeyPair();
        String game = UUID.randomUUID().toString();
        long now = 1_800_000_000_000L;
        String words = "ö".repeat(40);
        for (GameEvent.Kind kind : GameEvent.Kind.values()) {
            GameEvent message = new GameEvent(game, kind, 'T', 0,
                    ChatContent.encode(words.getBytes(StandardCharsets.UTF_8)));
            String encrypted = MessageLink.createStructured(message.wire(), UUID.randomUUID(), sender,
                    recipient, keys.getPublic(), now);
            MessageLink envelope = MessageLink.read(encrypted, now);
            ChatContent content = ChatContent.read(envelope.open(sender.getPublic(), keys.getPrivate()));
            assertEquals("B", content.kind);
            assertEquals(kind.title, content.second);
            assertEquals(words, GameEvent.read(content.wire).chat());
        }
    }

    @Test public void eitherPlayerCanEndAnyGameRegardlessOfTurn() throws Exception {
        for (GameEvent.Kind kind : GameEvent.Kind.values()) {
            SharedPreferences host = preferences();
            SharedPreferences guest = preferences();
            String id = UUID.randomUUID().toString();
            GameEvent invite = new GameEvent(id, kind, 'I', 0, "");
            GameEvent accept = new GameEvent(id, kind, 'A', 0, "");
            GameEvent end = new GameEvent(id, kind, 'X', 0, "");
            assertTrue(apply(host, invite, true));
            assertTrue(apply(guest, invite, false));
            apply(guest, accept, true);
            apply(host, accept, false);

            GameMatch atGuest = GameStore.read(guest, "peer", id);
            assertFalse(atGuest.canPlay());
            assertTrue(atGuest.canEnd());
            apply(guest, end, true);
            apply(host, end, false);
            apply(host, end, false);

            for (SharedPreferences phone : new SharedPreferences[]{host, guest}) {
                GameMatch match = GameStore.read(phone, "peer", id);
                assertTrue(match.ended());
                assertFalse(match.canPlay());
                assertFalse(match.canReady());
                assertFalse(match.canEnd());
            }
        }
    }

    @Test public void endCanArriveBeforePendingMovesAndCannotBeReopenedByThem() throws Exception {
        SharedPreferences host = preferences();
        SharedPreferences guest = preferences();
        GameEvent.Kind kind = GameEvent.Kind.CHESS;
        String id = UUID.randomUUID().toString();
        GameEvent invite = new GameEvent(id, kind, 'I', 0, "");
        GameEvent accept = new GameEvent(id, kind, 'A', 0, "");
        GameEvent end = new GameEvent(id, kind, 'X', 0, "");
        GameEvent move = new GameEvent(id, kind, 'M', 1, move("e2", "e4"));
        apply(host, invite, true);
        apply(guest, invite, false);
        apply(guest, accept, true);
        apply(host, accept, false);
        apply(host, move, true);
        apply(host, end, true);

        apply(guest, end, false);
        assertFalse(apply(guest, move, false));
        assertFalse(apply(guest, accept, false));
        assertTrue(GameStore.read(guest, "peer", id).ended());
        assertEquals(1, GameStore.read(guest, "peer", id).sequence);
        assertEquals('P', GameStore.read(guest, "peer", id).board.cells[cell("e2")]);
        assertThrows(IOException.class, () -> GameEvent.read(new GameEvent(id, kind, 'X', 2, "").wire()));
        assertThrows(IOException.class, () -> GameEvent.read(new GameEvent(id, kind, 'X', 0, "1").wire()));
    }

    @Test public void gameChatExpiresFromTheSignedSendTimeOnBothPhones() throws Exception {
        SharedPreferences sender = preferences();
        SharedPreferences receiver = preferences();
        String id = UUID.randomUUID().toString();
        GameEvent.Kind kind = GameEvent.Kind.REVERSI;
        GameEvent invite = new GameEvent(id, kind, 'I', 0, "");
        GameEvent message = new GameEvent(id, kind, 'T', 0,
                ChatContent.encode("Merhaba".getBytes(StandardCharsets.UTF_8)));
        apply(sender, invite, true);
        apply(receiver, invite, false);
        apply(sender, message, true, 10_000L, 10_000L);
        apply(receiver, message, false, 10_000L, 42_000L);

        for (SharedPreferences phone : new SharedPreferences[]{sender, receiver}) {
            assertEquals(70_000L, GameStore.chats(phone, "peer", id, 69_999L).get(0).expiresAt());
            assertTrue(GameStore.chats(phone, "peer", id, 70_000L).isEmpty());
            assertEquals(Long.MAX_VALUE, GameStore.purgeExpiredChat(phone, 70_000L));
            assertFalse(phone.getAll().containsKey("boardgame.peer." + id + ".chat"));
            assertNotNull(GameStore.read(phone, "peer", id));
        }

        apply(receiver, message, false, 10_000L, 70_000L);
        assertTrue(GameStore.chats(receiver, "peer", id, 70_000L).isEmpty());
        apply(receiver, message, false, 110_000L, 100_000L);
        assertEquals(160_000L, GameStore.chats(receiver, "peer", id, 100_000L).get(0).expiresAt());
    }

    @Test public void expiryRemovesLegacyChatAndOnlyTheExpiredGameChatFromOutbox() {
        SharedPreferences state = preferences();
        SharedPreferences.Editor editor = state.edit();
        String chat = "boardgame.peer." + UUID.randomUUID() + ".chat";
        editor.putString(chat, "+b2xk\n");
        editor.putString(MessageService.OUTBOX + "regular", "regular packet");
        editor.putString(MessageService.OUTBOX + "temporary", "game chat packet");
        GameStore.trackOutgoingChat(editor, "temporary", 5_000L);
        assertTrue(editor.commit());

        assertEquals(65_000L, GameStore.purgeExpiredChat(state, 64_999L));
        assertFalse(state.getAll().containsKey(chat));
        assertFalse(GameStore.outgoingChatExpired(state, "temporary", 64_999L));
        assertTrue(GameStore.outgoingChatExpired(state, "temporary", 65_000L));
        assertEquals(Long.MAX_VALUE, GameStore.purgeExpiredChat(state, 65_000L));
        assertFalse(state.getAll().containsKey(MessageService.OUTBOX + "temporary"));
        assertEquals("regular packet", state.getString(MessageService.OUTBOX + "regular", ""));
    }

    private static boolean apply(SharedPreferences state, GameEvent event, boolean outgoing) throws Exception {
        return apply(state, event, outgoing, 100L, 100L);
    }

    private static boolean apply(SharedPreferences state, GameEvent event, boolean outgoing, long sentAt, long now)
            throws Exception {
        SharedPreferences.Editor editor = state.edit();
        boolean invite = GameStore.apply(state, editor, "peer", GameEvent.read(event.wire()), outgoing, sentAt, now);
        editor.commit();
        return invite;
    }

    private static SharedPreferences preferences() {
        Map<String, Object> values = new HashMap<>();
        return (SharedPreferences) Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "getString", "getLong" -> values.getOrDefault(args[0], args[1]);
                    case "getAll" -> new HashMap<>(values);
                    case "edit" -> editor(values);
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static SharedPreferences.Editor editor(Map<String, Object> values) {
        Map<String, Object> pending = new HashMap<>();
        return (SharedPreferences.Editor) Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "putString", "putLong" -> { pending.put((String) args[0], args[1]); yield proxy; }
                    case "remove" -> { pending.put((String) args[0], null); yield proxy; }
                    case "commit", "apply" -> {
                        pending.forEach((key, value) -> {
                            if (value == null) values.remove(key);
                            else values.put(key, value);
                        });
                        yield method.getName().equals("commit") ? true : null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static GameMatch accepted(GameEvent.Kind kind) throws Exception {
        GameMatch match = new GameMatch(kind, true);
        match.apply(SECOND, 'A', "");
        return match;
    }

    private static String move(String from, String to) {
        return new GameBoard.Move(cell(from), cell(to)).wire();
    }

    private static int cell(String square) {
        return (8 - Character.digit(square.charAt(1), 10)) * 8 + square.charAt(0) - 'a';
    }
}
