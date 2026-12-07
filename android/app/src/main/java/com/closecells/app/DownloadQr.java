package com.closecells.app;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;

final class DownloadQr {
    static final String URL = "https://github.com/Omer8389/CloseCells/releases/latest/download/CloseCells.apk";

    private DownloadQr() {}

    static BitMatrix matrix() {
        try {
            return new QRCodeWriter().encode(URL, BarcodeFormat.QR_CODE, 0, 0);
        } catch (WriterException error) {
            throw new IllegalStateException("CloseCells indirme adresi QR koduna çevrilemedi", error);
        }
    }
}
