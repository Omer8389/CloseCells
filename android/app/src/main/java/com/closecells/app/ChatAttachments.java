package com.closecells.app;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.ContactsContract;
import android.provider.MediaStore;
import android.telephony.PhoneNumberUtils;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

final class ChatAttachments {
    static final int GALLERY = 52;
    static final int CAMERA = 53;
    static final int DOCUMENT = 54;
    static final int CONTACT = 55;
    static final int LOCATION = 56;
    private static final int SAVE_DOCUMENT = 57;
    private final Activity activity;
    private final SharedPreferences state;
    private final java.util.function.Consumer<String> changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private String recipient;
    private String capture;
    private String savingId;
    private LocationListener locationListener;
    private AlertDialog gameDialog;
    private String gamePeer;
    private String gameId;
    private TextView gameStatus;
    private final Button[] cells = new Button[9];
    private boolean staging;

    ChatAttachments(Activity activity, SharedPreferences state, java.util.function.Consumer<String> changed) {
        this.activity = activity;
        this.state = state;
        this.changed = changed;
    }

    void restore(Bundle bundle) {
        if (bundle == null) return;
        recipient = bundle.getString("attachment-peer");
        capture = bundle.getString("attachment-camera");
        savingId = bundle.getString("attachment-save");
    }

    void save(Bundle bundle) {
        bundle.putString("attachment-peer", recipient);
        bundle.putString("attachment-camera", capture);
        bundle.putString("attachment-save", savingId);
    }

    void pick(String peer, int request) {
        recipient = peer;
        try {
            Intent intent;
            switch (request) {
                case GALLERY:
                    intent = document("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
                    break;
                case CAMERA:
                    capture = UUID.randomUUID().toString();
                    if (!AttachmentFiles.file(activity, capture, ".capture").createNewFile()) throw new IOException();
                    Uri output = AttachmentFiles.uri(activity, capture, true);
                    intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, output)
                            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    intent.setClipData(ClipData.newRawUri("Fotoğraf", output));
                    break;
                case CONTACT:
                    intent = new Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI);
                    break;
                default:
                    intent = document("*/*");
                    break;
            }
            activity.startActivityForResult(intent, request);
        } catch (ActivityNotFoundException | IOException | SecurityException failure) {
            if (capture != null) AttachmentFiles.clean(activity, capture);
            capture = null;
            notice("Ek seçilemedi", "Bu işlem için telefondaki uygulamaları ve depolama alanını kontrol et.");
        }
    }

    private Intent document(String mime) {
        return new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime);
    }

    boolean result(int request, int result, Intent data) {
        if (request == SAVE_DOCUMENT) {
            String id = savingId;
            savingId = null;
            if (result == Activity.RESULT_OK && id != null && data != null && data.getData() != null) {
                export(id, data.getData());
            }
            return true;
        }
        if (request < GALLERY || request > CONTACT) return false;
        String peer = recipient;
        recipient = null;
        if (request == CAMERA) {
            String id = capture;
            capture = null;
            if (id == null) return true;
            activity.revokeUriPermission(AttachmentFiles.uri(activity, id, true),
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
            if (result == Activity.RESULT_OK && peer != null && cameraImage(id, data)) {
                confirm("Fotoğrafı gönder", "Çektiğin fotoğraf karşı tarafa gönderilecek.",
                        () -> stage(peer, request, null, id), () -> AttachmentFiles.clean(activity, id));
            } else {
                AttachmentFiles.clean(activity, id);
                if (result == Activity.RESULT_OK) notice("Fotoğraf alınamadı", "Kamerayı tekrar aç ve bir fotoğraf çek.");
            }
        } else if (result == Activity.RESULT_OK && peer != null && data != null && data.getData() != null) {
            Uri uri = data.getData();
            if (request == CONTACT) contact(peer, uri);
            else confirm(request == GALLERY ? "Medyayı gönder" : "Belgeyi gönder", "Dosya boyutu en fazla 8 MB.",
                    () -> stage(peer, request, uri, null), null);
        }
        return true;
    }

    private boolean cameraImage(String id, Intent data) {
        java.io.File captured = AttachmentFiles.file(activity, id, ".capture");
        if (captured.length() > 0) return true;
        Bundle extras = data == null ? null : data.getExtras();
        Object thumbnail = extras == null ? null : extras.get("data");
        if (!(thumbnail instanceof android.graphics.Bitmap)) return false;
        try (java.io.FileOutputStream output = new java.io.FileOutputStream(captured)) {
            return ((android.graphics.Bitmap) thumbnail).compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, output);
        } catch (IOException error) {
            return false;
        }
    }

    private void stage(String peer, int request, Uri uri, String camera) {
        if (staging) {
            if (camera != null) AttachmentFiles.clean(activity, camera);
            notice("Dosya hazırlanıyor", "Diğer dosyanın hazırlanmasını bekle.");
            return;
        }
        staging = true;
        UUID id = UUID.randomUUID();
        android.content.Context context = activity.getApplicationContext();
        new Thread(() -> {
            ChatContent content = null;
            String error = null;
            try (InputStream input = camera != null
                    ? new FileInputStream(AttachmentFiles.file(context, camera, ".capture"))
                    : context.getContentResolver().openInputStream(uri)) {
                AttachmentFiles.Info info = camera != null ? AttachmentFiles.info("Fotoğraf.jpg", "image/jpeg")
                        : AttachmentFiles.picked(context.getContentResolver(), uri, "Dosya");
                String kind = request == DOCUMENT ? "d" :
                        info.mime.startsWith("image/") ? "i" : info.mime.startsWith("video/") ? "v" : "";
                if (kind.isEmpty()) throw new IOException("Galeri üzerinden bir fotoğraf veya video seç.");
                content = AttachmentFiles.stage(context.getFilesDir(), id.toString(), info, kind, input);
            } catch (IOException failure) {
                error = failure.getMessage();
            } catch (GeneralSecurityException | RuntimeException failure) {
                error = "Dosyaya erişilemedi.";
            } finally {
                if (camera != null) AttachmentFiles.clean(context, camera);
            }
            ChatContent ready = content;
            String reason = error;
            main.post(() -> {
                staging = false;
                if (ready == null || !queue(peer, id, ready)) {
                    AttachmentFiles.clean(context, id.toString());
                    if (ready == null) notice("Dosya hazırlanamadı", reason == null ? "Dosyayı tekrar seç." : reason);
                }
            });
        }, "closecells-attachment").start();
    }

    private void contact(String peer, Uri uri) {
        String name = ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME;
        String number = ContactsContract.CommonDataKinds.Phone.NUMBER;
        try (Cursor cursor = activity.getContentResolver().query(uri, new String[]{name, number}, null, null, null)) {
            if (cursor == null || !cursor.moveToFirst()) throw new IOException();
            String phone = PhoneNumberUtils.extractNetworkPortion(cursor.getString(1));
            ChatContent content = ChatContent.read(ChatContent.contact(cursor.getString(0), phone));
            confirm("Kişiyi gönder", content.label(), () -> queue(peer, UUID.randomUUID(), content), null);
        } catch (IOException | RuntimeException error) {
            notice("Kişi seçilemedi", "Telefon numarası bulunan bir kişi seç.");
        }
    }

    void locate(String peer) {
        recipient = peer;
        if (!locationAllowed(Manifest.permission.ACCESS_COARSE_LOCATION)
                && !locationAllowed(Manifest.permission.ACCESS_FINE_LOCATION)) {
            activity.requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, LOCATION);
        } else locationResult();
    }

    void locationResult() {
        String peer = recipient;
        recipient = null;
        if (peer == null) return;
        if (!locationAllowed(Manifest.permission.ACCESS_COARSE_LOCATION)
                && !locationAllowed(Manifest.permission.ACCESS_FINE_LOCATION)) {
            notice("Konum izni gerekli", "Konum paylaşmak için uygulamaya konum izni ver.");
            return;
        }
        stopLocation();
        LocationManager manager = activity.getSystemService(LocationManager.class);
        locationListener = new LocationListener() {
            @Override public void onLocationChanged(Location location) {
                if (locationListener != this) return;
                stopLocation();
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    double lat = Math.round(location.getLatitude() * 1_000_000d) / 1_000_000d;
                    double lng = Math.round(location.getLongitude() * 1_000_000d) / 1_000_000d;
                    String coordinates = lat + ", " + lng;
                    confirm("Konumu gönder", coordinates, () -> send(peer, "L|" + lat + "|" + lng), null);
                }
            }
            @Override public void onProviderEnabled(String provider) {}
            @Override public void onProviderDisabled(String provider) {}
            @Override public void onStatusChanged(String provider, int status, Bundle extras) {}
        };
        boolean requested = false;
        for (String provider : new String[]{LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER}) {
            if (provider.equals(LocationManager.GPS_PROVIDER)
                    && !locationAllowed(Manifest.permission.ACCESS_FINE_LOCATION)) continue;
            try {
                if (!manager.isProviderEnabled(provider)) continue;
                manager.requestLocationUpdates(provider, 0, 0, locationListener, main.getLooper());
                requested = true;
            } catch (IllegalArgumentException | SecurityException ignored) { }
        }
        if (!requested) {
            stopLocation();
            notice("Konum alınamadı", "Telefonun konum ayarını aç ve tekrar dene.");
            return;
        }
        android.widget.Toast.makeText(activity, "Konum alınıyor…", android.widget.Toast.LENGTH_SHORT).show();
        LocationListener current = locationListener;
        main.postDelayed(() -> {
            if (current == locationListener) {
                stopLocation();
                notice("Konum alınamadı", "Konum sinyali olan bir yerden tekrar dene.");
            }
        }, 25_000);
    }

    private boolean locationAllowed(String permission) {
        return activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    void stopLocation() {
        if (locationListener != null) {
            try { activity.getSystemService(LocationManager.class).removeUpdates(locationListener); }
            catch (RuntimeException ignored) { }
            locationListener = null;
        }
    }

    void invite(String peer) {
        String game = UUID.randomUUID().toString();
        confirm("XOX başlat", "Bu sohbete oyun daveti gönder.", () -> {
            if (send(peer, "G|" + game + "|")) showGame(peer, game);
        }, null);
    }

    private boolean send(String peer, String wire) {
        try {
            return queue(peer, UUID.randomUUID(), ChatContent.read(wire));
        } catch (IOException invalid) {
            notice("Ek gönderilemedi", "Paylaşılacak bilgiyi kontrol et.");
            return false;
        }
    }

    private boolean queue(String peer, UUID id, ChatContent content) {
        if (!state.contains("contact." + peer) || !state.contains("encryption." + peer)) {
            notice("Ek gönderilemedi", "Önce kişiyle yeniden eşleş.");
            return false;
        }
        if (state.getAll().keySet().stream().filter(key -> key.startsWith(MessageService.OUTBOX)).count() >= 50) {
            notice("Gönderim kuyruğu dolu", "Bekleyen mesajların iletilmesini bekle.");
            return false;
        }
        try {
            long now = System.currentTimeMillis();
            byte[] encoded = Base64.getDecoder().decode(state.getString("encryption." + peer, ""));
            String frame = MessageLink.createStructured(content.wire, id, DeviceKeys.identity(), peer,
                    KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(encoded)), now);
            MessageLink link = MessageLink.read(frame, now);
            SharedPreferences.Editor editor = state.edit().putString(MessageService.OUTBOX + id, frame);
            boolean append = true;
            if ("G".equals(content.kind)) append = TicTacToe.apply(state, editor, peer, content, true);
            if ("F".equals(content.kind)) {
                editor.putString(AttachmentTransfer.OUT + id, AttachmentTransfer.outgoing(peer, content));
            }
            if (append) ChatHistory.append(state, editor, peer, content.label(), true, link,
                    "F".equals(content.kind) ? "F" : content.wire);
            if (!editor.commit()) throw new IOException();
            if (!activity.isDestroyed()) changed.accept(peer);
            MessageService.sendQueued();
            return true;
        } catch (IOException | GeneralSecurityException | JSONException | IllegalArgumentException failure) {
            notice("Ek gönderilemedi", "Bağlantıyı, eşleşmeyi ve depolama alanını kontrol et.");
            return false;
        }
    }

    String presentation(String peer, JSONObject row) {
        if ("F".equals(row.optString("content")) && ChatContent.uuid(row.optString("id"))) {
            AttachmentFiles.Info info = AttachmentFiles.ready(activity, fileId(peer, row));
            if (info != null) return row.optString("text") + "\n" + info.name + "\nDosya seçenekleri";
        }
        if (row.optString("content").startsWith("L|")) return "Paylaşılan konum\nHaritada aç";
        if (row.optString("content").startsWith("G|")) return "XOX\nOyunu aç";
        if (row.optString("content").startsWith("C|")) return row.optString("text") + "\nRehbere ekle";
        return row.optString("text");
    }

    static String fileId(String peer, JSONObject row) {
        String id = row.optString("id");
        return row.optBoolean("outgoing") ? id : AttachmentFiles.incomingId(peer, id);
    }

    void open(String peer, JSONObject row) {
        String wire = row.optString("content");
        try {
            if (wire.equals("F")) {
                String id = fileId(peer, row);
                AttachmentFiles.Info info = AttachmentFiles.ready(activity, id);
                if (info == null) {
                    notice("Dosya açılamadı", "Dosya bu telefonda bulunamadı.");
                    return;
                }
                new AlertDialog.Builder(activity).setTitle(info.name)
                        .setItems(new String[]{"Aç", "Telefona kaydet"}, (dialog, which) -> {
                            if (which == 0) openFile(id, info);
                            else chooseDestination(id, info);
                        }).setNegativeButton("Kapat", null).show();
                return;
            }
            ChatContent item = ChatContent.read(wire);
            if ("L".equals(item.kind)) {
                String coordinates = item.first + "," + item.second;
                try {
                    activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("geo:" + coordinates
                            + "?q=" + Uri.encode(coordinates))));
                } catch (ActivityNotFoundException unavailable) {
                    new AlertDialog.Builder(activity).setTitle("Paylaşılan konum").setMessage(coordinates)
                            .setNegativeButton("Kapat", null).setPositiveButton("Kopyala", (d, w) ->
                                    activity.getSystemService(ClipboardManager.class)
                                            .setPrimaryClip(ClipData.newPlainText("Konum", coordinates))).show();
                }
            } else if ("C".equals(item.kind)) {
                launch(new Intent(ContactsContract.Intents.Insert.ACTION).setType(ContactsContract.Contacts.CONTENT_TYPE)
                        .putExtra(ContactsContract.Intents.Insert.NAME, item.first)
                        .putExtra(ContactsContract.Intents.Insert.PHONE, item.second));
            } else if ("G".equals(item.kind)) showGame(peer, item.first);
        } catch (IOException | IllegalArgumentException invalid) {
            notice("Ek açılamadı", "Ek bilgisi geçersiz.");
        }
    }

    private void openFile(String id, AttachmentFiles.Info info) {
        Uri file = AttachmentFiles.uri(activity, id, false);
        Intent viewer = new Intent(Intent.ACTION_VIEW).setDataAndType(file, info.mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        viewer.setClipData(ClipData.newRawUri(info.name, file));
        Intent chooser = Intent.createChooser(viewer, info.name);
        chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS,
                new android.content.ComponentName[]{new android.content.ComponentName(activity, MainActivity.class)});
        launch(chooser);
    }

    private void chooseDestination(String id, AttachmentFiles.Info info) {
        savingId = id;
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(info.mime).putExtra(Intent.EXTRA_TITLE, info.name);
        try {
            activity.startActivityForResult(intent, SAVE_DOCUMENT);
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            savingId = null;
            notice("Dosya kaydedilemedi", "Telefonda dosya kaydedebilecek bir uygulama bulunamadı.");
        }
    }

    private void export(String id, Uri destination) {
        android.content.Context context = activity.getApplicationContext();
        new Thread(() -> {
            try (InputStream in = new FileInputStream(AttachmentFiles.file(context, id, ".ready"));
                 java.io.OutputStream out = context.getContentResolver().openOutputStream(destination, "wt")) {
                if (out == null) throw new IOException();
                byte[] bytes = new byte[16384];
                for (int count; (count = in.read(bytes)) != -1;) out.write(bytes, 0, count);
                main.post(() -> android.widget.Toast.makeText(context, "Dosya kaydedildi", android.widget.Toast.LENGTH_SHORT).show());
            } catch (IOException | RuntimeException error) {
                main.post(() -> notice("Dosya kaydedilemedi", "Depolama alanını kontrol et ve tekrar dene."));
            }
        }, "closecells-save-attachment").start();
    }

    private void launch(Intent intent) {
        try { activity.startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException unavailable) {
            notice("Ek açılamadı", "Bu ek için uygun bir uygulama bulunamadı.");
        }
    }

    private void showGame(String peer, String id) {
        if (TicTacToe.read(state, peer, id) == null) return;
        if (gameDialog != null) gameDialog.dismiss();
        gamePeer = peer;
        gameId = id;
        LinearLayout board = new LinearLayout(activity);
        board.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (16 * activity.getResources().getDisplayMetrics().density);
        board.setPadding(padding, 0, padding, 0);
        gameStatus = new TextView(activity);
        board.addView(gameStatus);
        for (int row = 0; row < 3; row++) {
            LinearLayout tiles = new LinearLayout(activity);
            board.addView(tiles);
            for (int col = 0; col < 3; col++) {
                int index = row * 3 + col;
                Button cell = new Button(activity);
                cells[index] = cell;
                cell.setTextSize(22);
                cell.setOnClickListener(view -> {
                    TicTacToe game = TicTacToe.read(state, peer, id);
                    if (game != null && game.canPlay() && TicTacToe.board(game.moves)[index] == ' ') {
                        send(peer, "G|" + id + "|" + game.moves + index);
                    }
                    refreshGame(peer);
                });
                tiles.addView(cell, new LinearLayout.LayoutParams(0, padding * 4, 1));
            }
        }
        gameDialog = new AlertDialog.Builder(activity).setTitle("XOX").setView(board)
                .setNegativeButton("Kapat", null).create();
        gameDialog.show();
        refreshGame(peer);
    }

    void refreshGame(String peer) {
        if (gameDialog == null || !gameDialog.isShowing() || !peer.equals(gamePeer)) return;
        TicTacToe game = TicTacToe.read(state, peer, gameId);
        if (game == null) return;
        char winner = TicTacToe.winner(game.moves);
        String status = winner != ' ' ? winner + " kazandı" : game.moves.length() == 9 ? "Berabere"
                : game.canPlay() ? "Sıra sende" : "Karşı tarafın sırası";
        gameStatus.setText((game.startedHere ? "Sen X" : "Sen O") + " · " + status);
        char[] board = TicTacToe.board(game.moves);
        for (int i = 0; i < cells.length; i++) {
            cells[i].setText(board[i] == ' ' ? "·" : Character.toString(board[i]));
            cells[i].setEnabled(board[i] == ' ' && game.canPlay());
            cells[i].setContentDescription("Kare " + (i + 1) + (board[i] == ' ' ? ", boş" : ", " + board[i]));
        }
    }

    private void confirm(String title, String message, Runnable send, Runnable cancel) {
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle(title).setMessage(message)
                .setPositiveButton("Gönder", (d, w) -> send.run()).setNegativeButton("Vazgeç", (d, w) -> {
                    if (cancel != null) cancel.run();
                }).create();
        if (cancel != null) dialog.setOnCancelListener(d -> cancel.run());
        dialog.show();
    }

    private void notice(String title, String message) {
        if (!activity.isFinishing() && !activity.isDestroyed()) {
            new AlertDialog.Builder(activity).setTitle(title).setMessage(message).setPositiveButton("Tamam", null).show();
        }
    }
}
