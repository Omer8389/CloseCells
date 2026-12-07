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
import android.telephony.PhoneNumberUtils;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.GeneralSecurityException;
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
    private static final int SCAN_DOCUMENT = 58;
    private final Activity activity;
    private final SharedPreferences state;
    private final java.util.function.BiConsumer<String, Boolean> changed;
    private final Handler main = new Handler(Looper.getMainLooper());
    private String recipient;
    private String savingId;
    private LocationListener locationListener;
    private final GameScreen games;
    private boolean staging;

    ChatAttachments(Activity activity, SharedPreferences state, java.util.function.BiConsumer<String, Boolean> changed) {
        this.activity = activity;
        this.state = state;
        this.changed = changed;
        games = new GameScreen(activity, state, this::send);
    }

    void restore(Bundle bundle) {
        if (bundle == null) return;
        recipient = bundle.getString("attachment-peer");
        savingId = bundle.getString("attachment-save");
    }

    void save(Bundle bundle) {
        bundle.putString("attachment-peer", recipient);
        bundle.putString("attachment-save", savingId);
    }

    void chooseDocument(String peer) {
        new AlertDialog.Builder(activity).setTitle("Belge")
                .setItems(new String[]{"Dosyadan belge gönder", "Arka kamerayla tara ve PDF gönder"},
                        (dialog, choice) -> {
                            if (choice == 0) pick(peer, DOCUMENT);
                            else {
                                recipient = peer;
                                activity.startActivityForResult(new Intent(activity, DocumentScanActivity.class), SCAN_DOCUMENT);
                            }
                        })
                .setNegativeButton("Vazgeç", null).show();
    }

    void pick(String peer, int request) {
        if (request == CAMERA && staging) {
            notice("Dosya hazırlanıyor", "Diğer dosyanın hazırlanmasını bekle.");
            return;
        }
        recipient = peer;
        try {
            Intent intent;
            switch (request) {
                case GALLERY:
                    intent = document("*/*").putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*", "video/*"});
                    break;
                case CAMERA:
                    intent = new Intent(activity, MediaEditorActivity.class)
                            .putExtra(CameraMedia.LARGE_VIDEO, InternetRelay.p2pOnly(state));
                    break;
                case CONTACT:
                    intent = new Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI);
                    break;
                default:
                    intent = document("*/*");
                    break;
            }
            activity.startActivityForResult(intent, request);
        } catch (ActivityNotFoundException | SecurityException failure) {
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
        if (request == SCAN_DOCUMENT) {
            String peer = recipient;
            recipient = null;
            String id = data == null ? null : data.getStringExtra(DocumentScanActivity.SCAN_ID);
            if (result == Activity.RESULT_OK && id != null && ChatContent.uuid(id)) {
                File pdf = DocumentScanActivity.output(activity, id);
                if (peer != null) stage(peer, DOCUMENT, null, pdf,
                        AttachmentFiles.info("Taranan-belge-" + java.time.LocalDate.now() + ".pdf", "application/pdf"));
                else pdf.delete();
            }
            return true;
        }
        if (request < GALLERY || request > CONTACT) return false;
        String peer = recipient;
        recipient = null;
        if (request == CAMERA) {
            String id = data == null ? null : data.getStringExtra(CameraMedia.ID);
            if (result == Activity.RESULT_OK && id != null && ChatContent.uuid(id)) {
                boolean video = data.getBooleanExtra(CameraMedia.VIDEO, false);
                File edited = CameraMedia.edited(activity, id, video);
                if (peer != null) stage(peer, GALLERY, null, edited,
                        AttachmentFiles.info(CameraMedia.name(video), CameraMedia.mime(video)));
                else edited.delete();
            }
        } else if (result == Activity.RESULT_OK && peer != null && data != null && data.getData() != null) {
            Uri uri = data.getData();
            if (request == CONTACT) contact(peer, uri);
            else {
                String detail = p2pVideo(uri)
                        ? "Büyük videolar yalnızca Sadece P2P yolu ile gönderilir."
                        : "Dosya boyutu en fazla 8 MB.";
                confirm(request == GALLERY ? "Medyayı gönder" : "Belgeyi gönder", detail,
                        () -> stage(peer, request, uri, null, null), null);
            }
        }
        return true;
    }

    private boolean p2pVideo(Uri uri) {
        if (!InternetRelay.p2pOnly(state)) return false;
        try {
            String mime = activity.getContentResolver().getType(uri);
            return mime != null && mime.startsWith("video/");
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private void stage(String peer, int request, Uri uri, File local, AttachmentFiles.Info localInfo) {
        if (staging) {
            if (local != null) local.delete();
            notice("Dosya hazırlanıyor", "Diğer dosyanın hazırlanmasını bekle.");
            return;
        }
        staging = true;
        boolean p2pOnly = InternetRelay.p2pOnly(state);
        UUID id = UUID.randomUUID();
        android.content.Context context = activity.getApplicationContext();
        new Thread(() -> {
            ChatContent content = null;
            String error = null;
            try (InputStream input = local != null ? new FileInputStream(local)
                    : context.getContentResolver().openInputStream(uri)) {
                AttachmentFiles.Info info = local != null ? localInfo
                        : AttachmentFiles.picked(context.getContentResolver(), uri, "Dosya");
                String kind = request == DOCUMENT ? "d" :
                        info.mime.startsWith("image/") ? "i" : info.mime.startsWith("video/") ? "v" : "";
                if (kind.isEmpty()) throw new IOException("Galeri üzerinden bir fotoğraf veya video seç.");
                content = p2pOnly && info.mime.startsWith("video/")
                        ? AttachmentFiles.stageP2pVideo(context.getFilesDir(), id.toString(), info, kind, input)
                        : AttachmentFiles.stage(context.getFilesDir(), id.toString(), info, kind, input);
            } catch (IOException failure) {
                error = failure.getMessage();
            } catch (GeneralSecurityException | RuntimeException failure) {
                error = "Dosyaya erişilemedi.";
            } finally {
                if (local != null) local.delete();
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

    void showGames(String peer) { games.choose(peer); }

    void respondToGame(GameStore.PendingInvite invite, boolean accept) {
        games.respond(invite.peer(), invite.id(), accept);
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
            String frame = GameStore.createFrame(state, peer, id, content.wire, now);
            MessageLink link = MessageLink.read(frame, now);
            SharedPreferences.Editor editor = state.edit().putString(MessageService.OUTBOX + id, frame);
            boolean append = true;
            boolean gameChat = false;
            if ("B".equals(content.kind)) {
                GameEvent event = GameEvent.read(content.wire);
                append = GameStore.apply(state, editor, peer, event, true, link.createdAt, now);
                gameChat = event.action() == 'T';
                if (gameChat) GameStore.trackOutgoingChat(editor, link.id, link.createdAt);
            }
            if ("F".equals(content.kind)) {
                editor.putString(AttachmentTransfer.OUT + id, AttachmentTransfer.outgoing(peer, content));
            }
            if (append) ChatHistory.append(state, editor, peer, content.label(), true, link,
                    "F".equals(content.kind) ? "F" : content.wire);
            if (!editor.commit()) throw new IOException();
            if (gameChat) MessageService.gameChatChanged();
            if (!activity.isDestroyed()) changed.accept(peer, append);
            MessageService.sendQueued();
            return true;
        } catch (IOException | GeneralSecurityException | JSONException | IllegalArgumentException failure) {
            notice("Ek gönderilemedi", "Bağlantıyı, eşleşmeyi ve depolama alanını kontrol et.");
            return false;
        }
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
            } else if ("B".equals(item.kind)) {
                games.open(peer, item.first);
            } else if ("G".equals(item.kind)) {
                notice("Önceki oyun kaydı", "Yeni bir oyun için sohbetin ek menüsündeki Oyun düğmesini kullan.");
            }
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

    void refreshGame(String peer) { games.refresh(peer); }

    void refreshOpenGame() { games.refresh(); }

    void closeGame() { games.close(); }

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
