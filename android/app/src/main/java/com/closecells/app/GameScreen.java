package com.closecells.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.Locale;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.BiPredicate;

final class GameScreen {
    private static final int INK = 0xFF103B36;
    private static final int MINT = 0xFFB7E8D2;
    private static final int PAPER = 0xFFF8F7F2;
    private static final int MUTED = 0xFFE9EFED;
    private static final int TEXT_ALPHA = 0xD9;
    private static final int CONTROL_ALPHA = 0xA8;

    private record BoardLook(int header, int frame, int light, int dark, int target) {
        static BoardLook forGame(GameEvent.Kind kind) {
            return switch (kind) {
                case CHESS -> new BoardLook(0xFF392723, 0xFF614638, 0xFFF2DFBC, 0xFFA47D62, 0xFFF2CA78);
                case DRAUGHTS -> new BoardLook(0xFF253640, 0xFF3B5560, 0xFFF2EADD, 0xFF87A1A7, 0xFFD6DD9E);
                case FLEET -> new BoardLook(0xFF153E51, 0xFF25546A, 0xFFB7DCE8, 0xFFACD3E1, 0xFFF7CB8D);
                case REVERSI -> new BoardLook(0xFF153B32, 0xFF245548, 0xFF75AA8F, 0xFF6DA087, 0xFFE5CB81);
            };
        }
    }

    private final Activity activity;
    private final SharedPreferences state;
    private final BiPredicate<String, String> send;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final Runnable chatExpiry = this::refreshChat;
    private Dialog dialog;
    private BoardLook look;
    private String peer;
    private String id;
    private TextView subtitle;
    private LinearLayout boardContent;
    private ScrollView chatScroll;
    private LinearLayout transcript;
    private EditText composer;
    private Button endButton;
    private ImageButton sendButton;
    private List<GameStore.Chat> displayed = Collections.emptyList();
    private int selected;
    private int displayedSequence;
    private boolean displayedEnded;
    private boolean verticalShip;
    private boolean ownFleet;

    GameScreen(Activity activity, SharedPreferences state, BiPredicate<String, String> send) {
        this.activity = activity;
        this.state = state;
        this.send = send;
    }

    void choose(String recipient) {
        GameEvent.Kind[] kinds = GameEvent.Kind.values();
        List<GameStore.SavedGame> saved = GameStore.games(state, recipient);
        String[] names = new String[kinds.length + (saved.isEmpty() ? 0 : 1)];
        for (int index = 0; index < kinds.length; index++) names[index] = kinds[index].title;
        if (!saved.isEmpty()) names[kinds.length] = "Kayıtlı oyunlar";
        new AlertDialog.Builder(activity).setTitle("Oyun seç")
                .setItems(names, (choice, which) -> {
                    if (which == kinds.length) {
                        openSaved(recipient, saved);
                        return;
                    }
                    openLobby(recipient, kinds[which]);
                }).setNegativeButton("Kapat", null).show();
    }

    private void openLobby(String recipient, GameEvent.Kind kind) {
        LinearLayout root = gamePage(recipient, kind);
        ScrollView scroll = new ScrollView(activity);
        LinearLayout panel = column();
        panel.setGravity(Gravity.CENTER_HORIZONTAL);
        panel.setPadding(dp(24), dp(28), dp(24), dp(28));
        ImageView symbol = new ImageView(activity);
        symbol.setImageResource(R.drawable.ic_attach_game);
        symbol.setColorFilter(Color.WHITE);
        symbol.setBackground(surface(BoardLook.forGame(kind).frame(), 24));
        symbol.setPadding(dp(26), dp(26), dp(26), dp(26));
        symbol.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        panel.addView(symbol, new LinearLayout.LayoutParams(dp(88), dp(88)));

        Button invite = button("Davet gönder", MINT, () -> {
            String game = UUID.randomUUID().toString();
            if (send.test(recipient, new GameEvent(game, kind, 'I', 0, "").wire())) open(recipient, game);
        });
        LinearLayout.LayoutParams inviteSize = new LinearLayout.LayoutParams(-1, -2);
        inviteSize.topMargin = dp(24);
        panel.addView(invite, inviteSize);
        scroll.addView(panel);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        showScreen(root);
    }

    private void openSaved(String recipient, List<GameStore.SavedGame> saved) {
        SimpleDateFormat date = new SimpleDateFormat("d MMM · HH:mm", new Locale("tr", "TR"));
        String[] labels = new String[saved.size()];
        for (int index = 0; index < labels.length; index++) {
            GameStore.SavedGame match = saved.get(index);
            labels[index] = match.kind().title + " · " + date.format(new Date(match.created()));
        }
        new AlertDialog.Builder(activity).setTitle("Kayıtlı oyunlar")
                .setItems(labels, (choice, which) -> open(recipient, saved.get(which).id()))
                .setNegativeButton("Kapat", null).show();
    }

    void open(String recipient, String game) {
        GameMatch match = read(recipient, game);
        if (match == null || activity.isFinishing() || activity.isDestroyed()) return;
        LinearLayout root = gamePage(recipient, match.kind);
        peer = recipient;
        id = game;
        look = BoardLook.forGame(match.kind);
        selected = -1;
        displayedSequence = -1;
        displayedEnded = false;
        verticalShip = ownFleet = false;
        displayed = Collections.emptyList();

        LinearLayout gameStatus = new LinearLayout(activity);
        gameStatus.setGravity(Gravity.CENTER_VERTICAL);
        gameStatus.setPadding(dp(14), dp(5), dp(12), dp(4));
        subtitle = label("", 14, INK);
        subtitle.setPadding(0, 0, dp(6), 0);
        gameStatus.addView(subtitle, new LinearLayout.LayoutParams(0, -2, 1));
        endButton = button("Oyunu sonlandır", 0xFFF8DDD8, this::confirmEnd);
        endButton.setTextColor(alpha(0xFF84342E, TEXT_ALPHA));
        endButton.setTextSize(13);
        gameStatus.addView(endButton, new LinearLayout.LayoutParams(-2, dp(44)));
        root.addView(gameStatus);

        ScrollView boardScroll = new ScrollView(activity) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                if (MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED) {
                    int available = MeasureSpec.getSize(heightSpec);
                    int reserveForChat = Math.min(dp(135), available * 2 / 3);
                    heightSpec = MeasureSpec.makeMeasureSpec(available - reserveForChat, MeasureSpec.AT_MOST);
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        boardScroll.setVerticalScrollBarEnabled(false);
        boardContent = column();
        boardContent.setGravity(Gravity.CENTER_HORIZONTAL);
        boardContent.setPadding(dp(12), dp(3), dp(12), dp(7));
        boardScroll.addView(boardContent);
        root.addView(boardScroll, new LinearLayout.LayoutParams(-1, -2));
        buildChat(root);
        showScreen(root);
        refresh();
    }

    private LinearLayout gamePage(String recipient, GameEvent.Kind kind) {
        close();
        id = null;
        LinearLayout root = column();
        root.setBackgroundColor(PAPER);
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(10), dp(8), dp(12), dp(8));
        header.setBackgroundColor(BoardLook.forGame(kind).header());
        Button back = button("‹", MINT, this::close);
        back.setContentDescription("Oyundan geri dön");
        back.setTextSize(24);
        header.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        LinearLayout heading = column();
        heading.setPadding(dp(10), 0, dp(6), 0);
        TextView title = label(kind.title, 20, Color.WHITE);
        title.setTypeface(null, Typeface.BOLD);
        heading.addView(title);
        String name = state.getString("contact." + recipient, "");
        if (!name.isEmpty()) heading.addView(label(name, 14, MINT));
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        Button help = button("Nasıl oynanır?", MUTED, () -> showRules(kind));
        help.setTextSize(13);
        header.addView(help, new LinearLayout.LayoutParams(-2, -2));
        root.addView(header);
        return root;
    }

    private void showScreen(LinearLayout root) {
        dialog = new Dialog(activity, android.R.style.Theme_Material_Light_NoActionBar);
        dialog.setContentView(root);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
        dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        dialog.setOnDismissListener(ignored -> {
            ui.removeCallbacks(chatExpiry);
            dialog = null;
        });
        dialog.show();
    }

    private void showRules(GameEvent.Kind kind) {
        String rules = switch (kind) {
            case CHESS -> "Beyaz başlar. Taşına, ardından vurgulanan hedef kareye dokun. Rakibin şahını mat eden kazanır."
                    + "\n\nPiyon ileri gider ve çapraz taş alır. At L biçiminde, fil çapraz, kale düz, vezir düz ve çapraz gider. Şah bir kare hareket eder. Son sıraya ulaşan piyon için terfi taşı seç.";
            case DRAUGHTS -> "Beyaz başlar. Taşlar ileriye veya yana bir kare gider. Rakip taşın üzerinden boş kareye atlayarak taş al."
                    + "\n\nAlma zorunludur. En çok taşı alan yolu seç ve gerekirse aynı taşla devam et. Son sıraya ulaşan taş dama olur ve düz çizgide birden fazla kare gidebilir. Hamle yapamayan oyuncu kaybeder.";
            case FLEET -> "Beş gemini yatay veya dikey yerleştir. İstersen Karıştır ile otomatik diz. Ardından Filomu hazırla düğmesine dokun."
                    + "\n\nİki filo hazır olunca sırayla birer atış yapılır. Sıra sendeyken Rakip denizi görünümünde bir kare seç. Rakibin tüm gemilerini ilk batıran kazanır.";
            case REVERSI -> "Siyah başlar. Rakibin bir veya daha fazla taşını kendi taşlarının arasına alacak boş bir kareye dokun. Arada kalan taşlar senin rengine döner."
                    + "\n\nYatay, dikey ve çapraz çizgiler geçerlidir. Hamlesi olmayan oyuncunun sırası geçer. İki oyuncu da hamle yapamadığında en çok taşı olan kazanır.";
        };
        new AlertDialog.Builder(activity).setTitle(kind.title + " · Nasıl oynanır?")
                .setMessage(rules).setPositiveButton("Kapat", null).show();
    }

    void respond(String recipient, String game, boolean accept) {
        GameMatch match = read(recipient, game);
        if (match == null || !match.awaitsLocalDecision()) return;
        char answer = accept ? 'A' : 'D';
        if (!send.test(recipient, new GameEvent(game, match.kind, answer, match.sequence, "").wire())) return;
        boolean alreadyOpen = dialog != null && game.equals(id) && recipient.equals(peer);
        if (accept && !alreadyOpen) open(recipient, game);
        if (!accept && alreadyOpen) close();
    }

    void close() {
        ui.removeCallbacks(chatExpiry);
        if (dialog != null) {
            dialog.setOnDismissListener(null);
            dialog.dismiss();
            dialog = null;
        }
    }

    void refresh(String recipient) {
        if (recipient.equals(peer)) refresh();
    }

    void refresh() {
        if (dialog == null || id == null) return;
        GameMatch match = read(peer, id);
        if (match == null) { close(); return; }
        subtitle.setText(status(match));
        endButton.setVisibility(match.canEnd() ? View.VISIBLE : View.GONE);
        boolean chatEnabled = !match.ended() && match.invitation != 'D';
        composer.setEnabled(chatEnabled);
        sendButton.setEnabled(chatEnabled);
        sendButton.setAlpha(chatEnabled ? 1f : .42f);
        if (match.sequence != displayedSequence || match.ended() != displayedEnded) {
            displayedSequence = match.sequence;
            displayedEnded = match.ended();
            drawBoard(match);
        }
        refreshChat();
    }

    private void refreshChat() {
        ui.removeCallbacks(chatExpiry);
        if (dialog == null) return;
        long now = System.currentTimeMillis();
        List<GameStore.Chat> messages = GameStore.chats(state, peer, id, now);
        if (!messages.equals(displayed)) {
            displayed = messages;
            drawChat();
        }
        long next = Long.MAX_VALUE;
        for (GameStore.Chat message : displayed) next = Math.min(next, message.expiresAt());
        if (next != Long.MAX_VALUE) ui.postDelayed(chatExpiry, next - now);
    }

    private void confirmEnd() {
        String recipient = peer;
        String matchId = id;
        GameMatch match = read(recipient, matchId);
        if (match == null || !match.canEnd()) return;
        new AlertDialog.Builder(activity).setTitle("Oyunu sonlandır?")
                .setMessage("Bu oyun iki oyuncu için de sona erecek.")
                .setNegativeButton("Vazgeç", null)
                .setPositiveButton("Sonlandır", (confirmation, which) ->
                        send.test(recipient, new GameEvent(matchId, match.kind, 'X', 0, "").wire()))
                .show();
    }

    private String status(GameMatch match) {
        if (match.ended()) return "Oyun sonlandırıldı";
        if (match.invitation == 'D') return "Davet reddedildi";
        if (!match.accepted()) return match.local == GameBoard.FIRST ? "Davet gönderildi · Onay bekleniyor" : "Oyun daveti";
        if (match.result() == GameBoard.DRAW) return "Berabere";
        if (match.result() != 0) return match.result() == match.local ? "Kazandın" : "Karşı taraf kazandı";
        if (match.settingFleet()) {
            return match.fleetLocked() ? "Filo hazır · Karşı taraf bekleniyor" : "Filonu yerleştir";
        }
        if (match.pendingShot >= 0) return "Atış sonucu bekleniyor";
        String turn = match.canPlay() ? "Sıra sende" : "Rakibin sırası";
        if (match.board instanceof ChessBoard chess && chess.checked()) turn += " · Şah";
        if (match.board instanceof ReversiBoard reversi) {
            return turn + " · Sen " + reversi.count(match.local) + " / Rakip " + reversi.count(-match.local);
        }
        return turn;
    }

    private void drawBoard(GameMatch match) {
        boardContent.removeAllViews();
        if (match.invitation == 'D') return;
        if (!match.accepted()) {
            if (match.awaitsLocalDecision()) {
                LinearLayout actions = new LinearLayout(activity);
                addAction(actions, button("Kabul et", MINT, () -> respond(peer, id, true)));
                addAction(actions, button("Reddet", MUTED, () -> respond(peer, id, false)));
                boardContent.addView(actions, new LinearLayout.LayoutParams(-1, -2));
            }
            return;
        }
        if (match.board == null) drawFleet(match);
        else drawPieces(match);
    }

    private void drawPieces(GameMatch match) {
        GameBoard board = match.board;
        List<GameBoard.Move> legal = match.canPlay() ? board.moves() : Collections.emptyList();
        if (legal.stream().noneMatch(move -> move.from() == selected)) selected = -1;
        int size = tileSize(8);
        boolean reversi = board instanceof ReversiBoard;
        boolean white = reversi ? match.local == GameBoard.SECOND : match.local == GameBoard.FIRST;
        TextView player = label(white ? "Beyaz taşlar" : "Siyah taşlar", 12, INK);
        player.setTypeface(null, Typeface.BOLD);
        player.setPadding(dp(8), dp(4), dp(8), dp(4));
        player.setBackground(surface(alpha(look.light(), CONTROL_ALPHA), 10));
        LinearLayout.LayoutParams playerSize = new LinearLayout.LayoutParams(-2, -2);
        playerSize.bottomMargin = dp(5);
        boardContent.addView(player, playerSize);

        boolean reversed = match.local == GameBoard.SECOND && !reversi;
        LinearLayout grid = grid(8, size, reversed);
        for (int row = 0; row < 8; row++) {
            LinearLayout line = gridRow(grid, 8, row, size, reversed);
            for (int col = 0; col < 8; col++) {
                int display = row * 8 + col;
                int square = reversed ? 63 - display : display;
                char piece = board.cells[square];
                boolean destination = legal.stream().anyMatch(move -> move.from() == selected && move.to() == square);
                boolean source = legal.stream().anyMatch(move -> move.from() == square);
                int fill = square == selected ? 0xFFE6AF55 : destination ? look.target()
                        : (row + col) % 2 == 0 ? look.light() : look.dark();
                TextView cell = tile(destination && piece == 0 ? "·" : "", fill, size, 29);
                if (piece != 0) drawPiece(cell, match.kind, piece, fill, size);
                cell.setContentDescription(boardCoordinate(square) + ", " + pieceLabel(match.kind, piece)
                        + (destination ? ", hamle yapılabilir" : ""));
                if (source || destination) cell.setOnClickListener(view -> chooseMove(square));
                line.addView(cell, new LinearLayout.LayoutParams(size, size));
            }
        }
    }

    private void drawPiece(TextView tile, GameEvent.Kind kind, char piece, int fill, int size) {
        boolean pale = kind == GameEvent.Kind.REVERSI ? Character.isLowerCase(piece) : Character.isUpperCase(piece);
        if (kind == GameEvent.Kind.CHESS) {
            // The filled chess glyph gives both sides the same silhouette and contrast.
            int index = "kqrbnp".indexOf(Character.toLowerCase(piece));
            if (index >= 0) tile.setText(Character.toString((char) ('♚' + index)));
            tile.setTextColor(pale ? 0xFFFFF5DB : 0xFF251A17);
            tile.setShadowLayer(dp(1), 0, dp(1), pale ? 0xAA463022 : 0x66E6D3A7);
            return;
        }

        int[] shades = pale ? new int[]{0xFFFFF6DD, 0xFFD7BF8B} : new int[]{0xFF465456, 0xFF131F25};
        GradientDrawable disk = new GradientDrawable(GradientDrawable.Orientation.TL_BR, shades);
        disk.setShape(GradientDrawable.OVAL);
        disk.setStroke(dp(1), pale ? 0xFF9D875D : 0xFF121B20);
        InsetDrawable rim = new InsetDrawable(disk, Math.round(size * .15f));
        tile.setBackground(new RippleDrawable(ColorStateList.valueOf(0x330A453C),
                new LayerDrawable(new Drawable[]{surface(fill, 3), rim}), surface(Color.WHITE, 3)));
        if (kind == GameEvent.Kind.DRAUGHTS && Character.toLowerCase(piece) == 'd') {
            tile.setText("✦");
            tile.setTextSize(14);
            tile.setTextColor(pale ? 0xFF715326 : 0xFFEFD6A2);
        }
    }

    private void chooseMove(int square) {
        GameMatch match = read(peer, id);
        if (match == null || !match.canPlay() || match.board == null) return;
        List<GameBoard.Move> moves = match.board.moves();
        List<GameBoard.Move> candidates = new java.util.ArrayList<>();
        for (GameBoard.Move move : moves) {
            if (move.from() == selected && move.to() == square) candidates.add(move);
        }
        if (candidates.size() > 1) {
            new AlertDialog.Builder(activity).setTitle("Piyon terfisi")
                    .setItems(new String[]{"Vezir", "Kale", "Fil", "At"}, (d, which) -> {
                        selected = -1;
                        send(match, 'M', candidates.get(which).wire());
                    }).show();
        } else if (!candidates.isEmpty()) {
            selected = -1;
            send(match, 'M', candidates.get(0).wire());
        } else if (moves.stream().anyMatch(move -> move.from() == square)) {
            selected = square;
            drawBoard(match);
        }
    }

    private void drawFleet(GameMatch match) {
        FleetBoard fleet = GameStore.fleet(state, peer, id);
        boolean setup = match.settingFleet();
        boolean showingOwn = setup || ownFleet;
        boolean placing = setup && !match.fleetLocked() && !match.ended();
        if (placing) {
            int placed = fleet.placed();
            if (placed < FleetBoard.LENGTHS.length) {
                boardContent.addView(label(FleetBoard.LENGTHS[placed] + " karelik geminin başına dokun.", 14, INK));
            }
            LinearLayout tools = new LinearLayout(activity);
            addAction(tools, button(verticalShip ? "Dikey" : "Yatay", MUTED, () -> {
                verticalShip = !verticalShip;
                drawBoard(match);
            }));
            addAction(tools, button("Karıştır", MUTED, () -> saveFleet(match, FleetBoard.shuffled(new Random()))));
            addAction(tools, button("Temizle", MUTED, () -> saveFleet(match, new FleetBoard())));
            boardContent.addView(tools, new LinearLayout.LayoutParams(-1, -2));
        } else if (!setup) {
            LinearLayout grids = new LinearLayout(activity);
            addAction(grids, button("Benim filom", ownFleet ? MINT : MUTED, () -> {
                ownFleet = true;
                drawBoard(match);
            }));
            addAction(grids, button("Rakip denizi", ownFleet ? MUTED : MINT, () -> {
                ownFleet = false;
                drawBoard(match);
            }));
            boardContent.addView(grids, new LinearLayout.LayoutParams(-1, -2));
        }
        int size = tileSize(10);
        LinearLayout grid = grid(10, size, false);
        int[] fired = match.firedBy(showingOwn ? -match.local : match.local);
        for (int row = 0; row < FleetBoard.SIZE; row++) {
            LinearLayout line = gridRow(grid, 10, row, size, false);
            for (int col = 0; col < FleetBoard.SIZE; col++) {
                int square = row * FleetBoard.SIZE + col;
                int strike = fired[square];
                boolean ship = showingOwn && fleet.ship(square);
                int fill = strike == FleetBoard.SUNK ? 0xFFF5AAA0 : strike == FleetBoard.HIT ? look.target()
                        : strike == FleetBoard.WATER ? 0xFFEAF6F9 : ship ? 0xFF5E94A8
                        : (row + col) % 2 == 0 ? look.light() : look.dark();
                String mark = strike == FleetBoard.SUNK ? "✚" : strike == FleetBoard.HIT ? "×"
                        : strike == FleetBoard.WATER ? "•" : ship ? "■"
                        : !showingOwn && match.pendingShot == square && match.turn() == match.local ? "…" : "";
                TextView cell = tile(mark, fill, size, 18);
                if (strike == FleetBoard.UNKNOWN && ship) cell.setTextColor(0xFFF5FDFF);
                String coordinate = (char) ('A' + row) + Integer.toString(col + 1);
                cell.setContentDescription(coordinate + (ship ? ", gemi" : "")
                        + (strike == FleetBoard.SUNK ? ", battı" : strike == FleetBoard.HIT ? ", isabet"
                        : strike == FleetBoard.WATER ? ", karavana" : ""));
                if (placing) {
                    cell.setOnClickListener(view -> {
                        if (fleet.place(square, verticalShip)) saveFleet(match, fleet);
                        else Toast.makeText(activity, "Gemi bu kareye sığmıyor.", Toast.LENGTH_SHORT).show();
                    });
                } else if (!showingOwn && match.canPlay() && strike == FleetBoard.UNKNOWN) {
                    cell.setOnClickListener(view -> send(match, 'F', Integer.toString(square)));
                }
                line.addView(cell, new LinearLayout.LayoutParams(size, size));
            }
        }
        if (placing) {
            Button ready = button(match.canReady() ? "Filomu hazırla" : "Rakibin filosu bekleniyor", MINT,
                    () -> send(match, 'R', ""));
            ready.setEnabled(match.canReady() && fleet.placed() == FleetBoard.LENGTHS.length);
            boardContent.addView(ready);
        }
    }

    private void saveFleet(GameMatch match, FleetBoard fleet) {
        if (!GameStore.saveFleet(state, peer, id, fleet)) {
            Toast.makeText(activity, "Filo kaydedilemedi.", Toast.LENGTH_SHORT).show();
        }
        drawBoard(match);
    }

    private void buildChat(LinearLayout root) {
        LinearLayout panel = column();
        panel.setBackgroundColor(alpha(Color.WHITE, 0xD9));
        panel.setPadding(dp(12), dp(6), dp(12), dp(6));
        View divider = new View(activity);
        divider.setBackgroundColor(0x88BCD0C8);
        root.addView(divider, new LinearLayout.LayoutParams(-1, dp(1)));

        LinearLayout chatHeader = new LinearLayout(activity);
        chatHeader.setGravity(Gravity.CENTER_VERTICAL);
        TextView heading = label("Oyun sohbeti", 12, INK);
        heading.setTypeface(null, Typeface.BOLD);
        chatHeader.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        chatHeader.addView(label("60 sn sonra silinir", 11, 0xFF526A63));
        panel.addView(chatHeader);

        chatScroll = new ScrollView(activity);
        chatScroll.setFillViewport(true);
        transcript = column();
        transcript.setGravity(Gravity.BOTTOM);
        chatScroll.addView(transcript);
        panel.addView(chatScroll, new LinearLayout.LayoutParams(-1, 0, 1));

        LinearLayout input = new LinearLayout(activity);
        input.setGravity(Gravity.CENTER_VERTICAL);
        composer = new EditText(activity);
        composer.setHint("Mesaj yaz");
        composer.setTextColor(alpha(INK, TEXT_ALPHA));
        composer.setHintTextColor(alpha(INK, 0x9E));
        composer.setTextSize(13);
        composer.setMaxLines(2);
        composer.setMinHeight(dp(38));
        composer.setPadding(dp(10), dp(4), dp(7), dp(4));
        composer.setBackground(background(alpha(MUTED, CONTROL_ALPHA), 10));
        composer.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        LinearLayout.LayoutParams field = new LinearLayout.LayoutParams(0, -2, 1);
        field.setMarginEnd(dp(3));
        input.addView(composer, field);
        sendButton = new ImageButton(activity);
        sendButton.setImageResource(R.drawable.ic_send_chat);
        sendButton.setContentDescription("Gönder");
        sendButton.setColorFilter(alpha(INK, TEXT_ALPHA));
        sendButton.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        sendButton.setBackground(new InsetDrawable(background(alpha(MINT, CONTROL_ALPHA), 9),
                dp(5), dp(7), dp(5), dp(7)));
        sendButton.setPadding(dp(13), dp(13), dp(13), dp(13));
        sendButton.setOnClickListener(view -> sendChat());
        input.addView(sendButton, new LinearLayout.LayoutParams(dp(44), dp(44)));
        panel.addView(input);
        root.addView(panel, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void drawChat() {
        transcript.removeAllViews();
        for (GameStore.Chat message : displayed) {
            TextView bubble = label(message.text(), 12, INK);
            bubble.setContentDescription((message.outgoing() ? "Sen: " : "Rakip: ") + message.text());
            bubble.setPadding(dp(8), dp(3), dp(8), dp(3));
            bubble.setBackground(background(alpha(message.outgoing() ? MINT : MUTED, CONTROL_ALPHA), 9));
            LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-2, -2);
            size.gravity = message.outgoing() ? Gravity.END : Gravity.START;
            size.bottomMargin = dp(3);
            bubble.setMaxWidth(activity.getResources().getDisplayMetrics().widthPixels * 4 / 5);
            bubble.setOnLongClickListener(view -> {
                if (message.expiresAt() <= System.currentTimeMillis()) return true;
                new AlertDialog.Builder(activity).setTitle("Mesaj seçenekleri")
                        .setItems(new String[]{"Başka uygulamada paylaş"}, (menu, which) -> {
                            if (message.expiresAt() <= System.currentTimeMillis()) return;
                            try {
                                ShareSheet.text(activity, message.text(), "Mesajı paylaş");
                            } catch (SecurityException | android.content.ActivityNotFoundException unavailable) {
                                Toast.makeText(activity, "Mesaj paylaşılamadı.", Toast.LENGTH_SHORT).show();
                            }
                        }).setNegativeButton("Vazgeç", null).show();
                return true;
            });
            transcript.addView(bubble, size);
        }
        chatScroll.post(() -> chatScroll.scrollTo(0, transcript.getHeight()));
    }

    private void sendChat() {
        GameMatch match = read(peer, id);
        if (match == null || match.ended() || match.invitation == 'D') return;
        String message = composer.getText().toString().trim();
        if (message.isEmpty()) return;
        byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > GameEvent.CHAT_BYTES) {
            composer.setError("Mesajı kısalt. Oyun sohbetinde sınır 80 bayt.");
            return;
        }
        if (send.test(peer, new GameEvent(id, match.kind, 'T', 0, ChatContent.encode(bytes)).wire())) {
            composer.setText("");
        }
    }

    private void send(GameMatch match, char action, String data) {
        send.test(peer, new GameEvent(id, match.kind, action, match.sequence, data).wire());
    }

    private GameMatch read(String recipient, String game) {
        try { return GameStore.read(state, recipient, game); }
        catch (IOException | IllegalArgumentException failure) {
            Toast.makeText(activity, "Oyun açılamadı.", Toast.LENGTH_SHORT).show();
            return null;
        }
    }

    private static String pieceLabel(GameEvent.Kind kind, char piece) {
        if (piece == 0) return "boş";
        if (kind == GameEvent.Kind.REVERSI) return piece == 'D' ? "siyah disk" : "beyaz disk";
        String side = Character.isUpperCase(piece) ? "beyaz " : "siyah ";
        return side + switch (Character.toLowerCase(piece)) {
            case 'k' -> "şah";
            case 'q' -> "vezir";
            case 'r' -> "kale";
            case 'b' -> "fil";
            case 'n' -> "at";
            case 'p' -> "piyon";
            case 'm' -> "taş";
            default -> "dama taşı";
        };
    }

    private static String boardCoordinate(int square) {
        return Character.toString((char) ('a' + square % 8)) + (8 - square / 8);
    }

    private LinearLayout grid(int columns, int size, boolean reversed) {
        LinearLayout grid = column();
        grid.setBackground(surface(look.frame(), 12));
        grid.setPadding(dp(6), dp(3), dp(6), dp(6));
        grid.setElevation(dp(2));
        boardContent.addView(grid);
        LinearLayout coordinates = new LinearLayout(activity);
        grid.addView(coordinates);
        coordinates.addView(new View(activity), new LinearLayout.LayoutParams(dp(18), dp(20)));
        for (int col = 0; col < columns; col++) {
            int file = reversed ? columns - 1 - col : col;
            String name = columns == 10 ? Integer.toString(file + 1) : Character.toString((char) ('a' + file));
            TextView coordinate = label(name, 11, Color.WHITE);
            coordinate.setGravity(Gravity.CENTER);
            coordinates.addView(coordinate, new LinearLayout.LayoutParams(size, dp(20)));
        }
        return grid;
    }

    private LinearLayout gridRow(LinearLayout grid, int columns, int row, int size, boolean reversed) {
        LinearLayout line = new LinearLayout(activity);
        grid.addView(line);
        String name = columns == 10 ? Character.toString((char) ('A' + row))
                : Integer.toString(reversed ? row + 1 : columns - row);
        TextView coordinate = label(name, 11, Color.WHITE);
        coordinate.setGravity(Gravity.CENTER);
        line.addView(coordinate, new LinearLayout.LayoutParams(dp(18), size));
        return line;
    }

    private int tileSize(int columns) {
        int room = activity.getResources().getDisplayMetrics().widthPixels - dp(24) - 2 * dp(6) - dp(18);
        return Math.max(1, Math.min(dp(44), room / columns));
    }

    private TextView tile(String text, int color, int size, int font) {
        TextView tile = label(text, Math.min(font, Math.max(12, (int) (size / activity.getResources()
                .getDisplayMetrics().density * .77))), INK);
        tile.setGravity(Gravity.CENTER);
        tile.setBackground(background(color, 3));
        return tile;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(activity);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView label(String text, int font, int color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextColor(alpha(color, TEXT_ALPHA));
        view.setTextSize(font);
        return view;
    }

    private Button button(String text, int fill, Runnable action) {
        Button button = new Button(activity);
        button.setText(text);
        button.setAllCaps(false);
        button.setTextColor(alpha(INK, TEXT_ALPHA));
        button.setBackground(background(alpha(fill, CONTROL_ALPHA), 12));
        button.setStateListAnimator(null);
        button.setMinHeight(dp(42));
        button.setPadding(dp(8), 0, dp(8), 0);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private void addAction(LinearLayout line, Button button) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(0, -2, 1);
        size.setMargins(dp(3), dp(4), dp(3), dp(4));
        line.addView(button, size);
    }

    private RippleDrawable background(int color, int radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x220A453C), surface(color, radius),
                surface(Color.WHITE, radius));
    }

    private GradientDrawable surface(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private static int alpha(int color, int opacity) {
        return (color & 0x00FFFFFF) | (opacity << 24);
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
