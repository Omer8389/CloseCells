package com.closecells.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;

final class ShareSheet {
    static void text(Activity activity, String content, String title) {
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, content);
        activity.startActivity(Intent.createChooser(send, title));
    }

    static void file(Activity activity, Uri uri, String mime, String title) {
        Intent send = new Intent(Intent.ACTION_SEND).setType(mime)
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        send.setClipData(ClipData.newUri(activity.getContentResolver(), "CloseCells", uri));
        activity.startActivity(Intent.createChooser(send, title));
    }
}
