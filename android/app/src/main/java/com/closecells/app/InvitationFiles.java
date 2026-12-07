package com.closecells.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public final class InvitationFiles extends ContentProvider {
    static final String MIME = "application/octet-stream";
    private static final String SETTINGS = "CloseCells-Internet-Ayarlari.closecells";
    private static final String LEGACY_SETTINGS = "CloseCells-Internet-Ayarlari.txt";
    private static final String MAGIC = "CloseCells/Invite/1\n";
    private static final int MAX_FILE = DirectInvite.MAX_WIRE + 32;

    static Uri create(Context context, String payload, String name) throws IOException {
        return write(context, MAGIC + payload, name);
    }

    static Uri createSettings(Context context, RelaySettings settings) throws IOException {
        return write(context, settings.asText(), SETTINGS);
    }

    private static Uri write(Context context, String text, String name) throws IOException {
        File root = new File(context.getCacheDir(), "invitations");
        File[] older = root.listFiles();
        if (older != null) for (File old : older) {
            if (old.lastModified() < System.currentTimeMillis() - PairingLink.LIFETIME) {
                File[] items = old.listFiles();
                if (items != null) for (File item : items) item.delete();
                old.delete();
            }
        }
        String id = UUID.randomUUID().toString();
        File dir = new File(root, id);
        if (!dir.mkdirs()) throw new IOException("Paylaşım dosyası oluşturulamadı.");
        try (FileOutputStream out = new FileOutputStream(new File(dir, name))) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        return new Uri.Builder().scheme("content").authority(context.getPackageName() + ".invitations")
                .appendPath(id).appendPath(name).build();
    }

    static String read(InputStream input) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        byte[] buffer = new byte[512];
        int length;
        while ((length = input.read(buffer)) != -1) {
            if (output.size() + length > MAX_FILE) throw new IOException("Bu dosya CloseCells daveti değil.");
            output.write(buffer, 0, length);
        }
        String data = new String(output.toByteArray(), StandardCharsets.US_ASCII);
        if (!data.startsWith(MAGIC)) throw new IOException("Bu dosya CloseCells daveti değil.");
        String payload = data.substring(MAGIC.length()).trim();
        if (!payload.startsWith(DirectInvite.PREFIX) && !payload.startsWith(PairingLink.PREFIX)
                && !payload.startsWith(InviteReceipt.ACK)) {
            throw new IOException("Bu dosya CloseCells daveti değil.");
        }
        return payload;
    }

    @Override public boolean onCreate() { return true; }

    private File file(Uri uri) throws FileNotFoundException {
        if (getContext() == null || uri.getPathSegments().size() != 2) throw new FileNotFoundException();
        String id = uri.getPathSegments().get(0);
        String name = uri.getPathSegments().get(1);
        if (!id.matches("[a-f0-9-]{36}")
                || !(SETTINGS.equals(name) || LEGACY_SETTINGS.equals(name)
                || name.matches("CloseCells-(Davet|Kabul|Onay|P2P-Davet|P2P-Yanit)\\.closecells"))) {
            throw new FileNotFoundException();
        }
        File result = new File(new File(new File(getContext().getCacheDir(), "invitations"), id), name);
        if (!result.isFile()) throw new FileNotFoundException();
        return result;
    }

    @Override public String getType(Uri uri) {
        return LEGACY_SETTINGS.equals(uri.getLastPathSegment()) ? "text/plain" : MIME;
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) {
        String[] columns = projection == null
                ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor cursor = new MatrixCursor(columns, 1);
        try {
            File file = file(uri);
            MatrixCursor.RowBuilder row = cursor.newRow();
            for (String column : columns) {
                if (OpenableColumns.DISPLAY_NAME.equals(column)) row.add(file.getName());
                else if (OpenableColumns.SIZE.equals(column)) row.add(file.length());
                else row.add(null);
            }
        } catch (FileNotFoundException ignored) { }
        return cursor;
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file(uri), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
        throw new UnsupportedOperationException();
    }
}
