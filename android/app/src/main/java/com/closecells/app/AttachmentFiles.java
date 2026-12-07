package com.closecells.app;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

public final class AttachmentFiles extends ContentProvider {
    private static final SecureRandom RANDOM = new SecureRandom();

    static final class Info {
        final String name;
        final String mime;
        Info(String name, String mime) {
            this.name = name;
            this.mime = mime;
        }
    }

    static File file(Context context, String id, String suffix) {
        return localFile(context.getFilesDir(), id, suffix);
    }

    static File localFile(File directory, String id, String suffix) {
        if (!ChatContent.uuid(id)) throw new IllegalArgumentException("Geçersiz dosya kimliği.");
        return new File(directory, "attachment-" + id + suffix);
    }

    static String incomingId(String sender, String id) {
        return UUID.nameUUIDFromBytes((sender + "\n" + id)
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII)).toString();
    }

    static Uri uri(Context context, String id, boolean capture) {
        return uri(context, id, capture ? "capture" : "open");
    }

    static Uri captureUri(Context context, String id, boolean video) {
        return uri(context, id, video ? "record" : "capture");
    }

    private static Uri uri(Context context, String id, String route) {
        return new Uri.Builder().scheme(ContentResolver.SCHEME_CONTENT)
                .authority(context.getPackageName() + ".attachments")
                .appendPath(route).appendPath(id).build();
    }

    static Info picked(ContentResolver resolver, Uri uri, String fallback) {
        String name = fallback;
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        }
        return info(name, resolver.getType(uri));
    }

    static Info info(String name, String mime) {
        String clean = name == null ? "" : name.replaceAll("[\\p{Cntrl}\\p{Cf}/\\\\]", "_").trim();
        if (clean.length() > 180) clean = clean.substring(0, 180);
        String type = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        if (!type.matches("[a-z0-9][a-z0-9.+_-]{0,79}/[a-z0-9][a-z0-9.+_-]{0,79}")) {
            type = "application/octet-stream";
        }
        return new Info(clean.isEmpty() ? "Dosya" : clean, type);
    }

    static ChatContent stage(File directory, String id, Info info, String category, InputStream source)
            throws IOException, GeneralSecurityException {
        if (source == null) throw new FileNotFoundException();
        byte[] key = new byte[32];
        byte[] nonce = new byte[12];
        RANDOM.nextBytes(key);
        RANDOM.nextBytes(nonce);
        ByteArrayOutputStream contents = new ByteArrayOutputStream();
        DataOutputStream header = new DataOutputStream(contents);
        header.writeUTF(info.name);
        header.writeUTF(info.mime);
        int dataOffset = contents.size();
        byte[] buffer = new byte[16384];
        for (int count; (count = source.read(buffer)) != -1;) {
            if (contents.size() + count - dataOffset > ChatContent.FILE_LIMIT) {
                throw new IOException("Dosya başına üst sınır 8 MB.");
            }
            contents.write(buffer, 0, count);
        }
        if (contents.size() == dataOffset) throw new IOException("Dosya boş.");
        byte[] plain = contents.toByteArray();
        byte[] sealed = cipher(Cipher.ENCRYPT_MODE, id, key, nonce).doFinal(plain);
        Files.write(localFile(directory, id, ".sealed").toPath(), sealed);
        publish(directory, id, plain, category);
        return ChatContent.read("F|" + category + "|" + sealed.length + "|" + ChatContent.encode(key)
                + "|" + ChatContent.encode(nonce));
    }

    static ChatContent stageP2pVideo(File directory, String id, Info info, String category, InputStream source)
            throws IOException, GeneralSecurityException {
        if (source == null) throw new FileNotFoundException();
        if (!info.mime.startsWith("video/")) throw new IOException("Bir video dosyası seç.");
        File staged = localFile(directory, id, ".video.tmp");
        try {
            long size = Files.copy(source, staged.toPath(), StandardCopyOption.REPLACE_EXISTING);
            if (size <= ChatContent.FILE_LIMIT) {
                try (InputStream input = Files.newInputStream(staged.toPath())) {
                    return stage(directory, id, info, category, input);
                }
            }
            byte[] key = new byte[32];
            byte[] nonce = new byte[12];
            RANDOM.nextBytes(key);
            RANDOM.nextBytes(nonce);
            ByteArrayOutputStream metadata = new ByteArrayOutputStream();
            try (DataOutputStream header = new DataOutputStream(metadata)) {
                header.writeUTF(info.name);
                header.writeUTF(info.mime);
            }
            File sealed = localFile(directory, id, ".sealed");
            LargeVideoEncryption.seal(staged.toPath(), sealed.toPath(), metadata.toByteArray(), id, key, nonce);
            ChatContent content = ChatContent.read("V|" + sealed.length() + "|" + ChatContent.encode(key)
                    + "|" + ChatContent.encode(nonce));
            publishFile(directory, id, info, staged);
            return content;
        } finally {
            staged.delete();
        }
    }

    static void finish(File directory, String fileId, String messageId, ChatContent content) throws IOException, GeneralSecurityException {
        File part = localFile(directory, fileId, ".part");
        if (part.length() != content.length) throw new IOException("Aktarım eksik.");
        if (content.largeVideo()) {
            File temp = localFile(directory, fileId, ".tmp");
            try {
                byte[] metadata = LargeVideoEncryption.open(part.toPath(), temp.toPath(), messageId, content);
                try (DataInputStream header = new DataInputStream(new ByteArrayInputStream(metadata))) {
                    Info info = info(header.readUTF(), header.readUTF());
                    if (!info.mime.startsWith("video/") || header.read() != -1) {
                        throw new GeneralSecurityException("Geçersiz video bilgisi.");
                    }
                    publishFile(directory, fileId, info, temp);
                }
            } finally {
                temp.delete();
            }
            return;
        }
        byte[] sealed = Files.readAllBytes(part.toPath());
        byte[] plain = cipher(Cipher.DECRYPT_MODE, messageId, content.key, content.nonce).doFinal(sealed);
        publish(directory, fileId, plain, content.first);
    }

    private static Cipher cipher(int mode, String id, byte[] key, byte[] nonce) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
        cipher.updateAAD(id.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        return cipher;
    }

    private static void publish(File directory, String id, byte[] plain, String category) throws IOException {
        DataInputStream data = new DataInputStream(new ByteArrayInputStream(plain));
        Info info = info(data.readUTF(), data.readUTF());
        if (data.available() == 0 || data.available() > ChatContent.FILE_LIMIT
                || (category.equals("i") && !info.mime.startsWith("image/"))
                || (category.equals("v") && !info.mime.startsWith("video/"))) throw new IOException("Geçersiz dosya.");
        File temp = localFile(directory, id, ".tmp");
        try (java.io.FileOutputStream output = new java.io.FileOutputStream(temp)) {
            output.write(plain, plain.length - data.available(), data.available());
        }
        publishFile(directory, id, info, temp);
    }

    private static void publishFile(File directory, String id, Info info, File temp) throws IOException {
        try (DataOutputStream metadata = new DataOutputStream(Files.newOutputStream(localFile(directory, id, ".info").toPath()))) {
            metadata.writeUTF(info.name);
            metadata.writeUTF(info.mime);
        }
        Files.move(temp.toPath(), localFile(directory, id, ".ready").toPath(),
                StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    static Info ready(Context context, String id) {
        if (!file(context, id, ".ready").isFile()) return null;
        try (DataInputStream input = new DataInputStream(Files.newInputStream(file(context, id, ".info").toPath()))) {
            return info(input.readUTF(), input.readUTF());
        } catch (IOException ignored) {
            return null;
        }
    }

    static void clean(Context context, String id) {
        for (String suffix : new String[]{".ready", ".info", ".tmp", ".sealed", ".part", ".capture", ".video.tmp"}) {
            file(context, id, suffix).delete();
        }
    }

    private String id(Uri uri, String route) {
        List<String> parts = uri.getPathSegments();
        if (parts.size() != 2 || !route.equals(parts.get(0)) || !ChatContent.uuid(parts.get(1))) {
            throw new IllegalArgumentException("Geçersiz dosya adresi.");
        }
        return parts.get(1);
    }

    @Override public boolean onCreate() { return true; }

    private static String route(Uri uri) {
        return uri.getPathSegments().isEmpty() ? "" : uri.getPathSegments().get(0);
    }

    private static boolean takingMedia(String route) {
        return "capture".equals(route) || "record".equals(route);
    }

    @Override public String getType(Uri uri) {
        String route = route(uri);
        if (takingMedia(route)) {
            id(uri, route);
            return CameraMedia.mime("record".equals(route));
        }
        Info info = ready(getContext(), id(uri, "open"));
        return info == null ? "application/octet-stream" : info.mime;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        String route = route(uri);
        boolean capture = takingMedia(route);
        String id = id(uri, capture ? route : "open");
        boolean video = "record".equals(route);
        Info info = capture ? info(video ? "Video.mp4" : "Fotoğraf.jpg", CameraMedia.mime(video)) : ready(getContext(), id);
        if (info == null) return null;
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor result = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = result.newRow();
        File local = file(getContext(), id, capture ? ".capture" : ".ready");
        for (String column : columns) {
            if (OpenableColumns.DISPLAY_NAME.equals(column)) row.add(info.name);
            else if (OpenableColumns.SIZE.equals(column)) row.add(local.length());
            else row.add(null);
        }
        return result;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String route = route(uri);
        boolean capture = takingMedia(route);
        String id = id(uri, capture ? route : "open");
        File local = file(getContext(), id, capture ? ".capture" : ".ready");
        if (!local.isFile() || (!capture && !"r".equals(mode))) throw new FileNotFoundException();
        int flags = ParcelFileDescriptor.MODE_READ_ONLY;
        if (capture && !"r".equals(mode)) {
            flags = ParcelFileDescriptor.MODE_READ_WRITE;
            if (mode.contains("w") && !mode.equals("rw")) flags |= ParcelFileDescriptor.MODE_TRUNCATE;
        }
        return ParcelFileDescriptor.open(local, flags);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
