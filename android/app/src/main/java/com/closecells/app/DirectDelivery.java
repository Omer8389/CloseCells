package com.closecells.app;

import java.util.function.BooleanSupplier;

final class DirectDelivery {
    static final long CONNECT_MS = 24_000;
    static final long RECEIPT_MS = 6_000;

    private final long receiptWait;
    private long deadline;
    private boolean sent;
    private boolean fallback;

    DirectDelivery(long now) {
        this(now, RECEIPT_MS);
    }

    DirectDelivery(long now, long receiptWait) {
        this.receiptWait = receiptWait;
        deadline = now + CONNECT_MS;
    }

    boolean update(long now, BooleanSupplier sendDirect) {
        if (fallback || now >= deadline) {
            fallback = true;
            return true;
        }
        if (!sent && sendDirect.getAsBoolean()) {
            sent = true;
            deadline = now + receiptWait;
        }
        return false;
    }

    boolean retryDirect(long now, BooleanSupplier sendDirect) {
        if (sent && now < deadline) return false;
        if (!sendDirect.getAsBoolean()) return false;
        sent = true;
        deadline = now + receiptWait;
        return true;
    }

    void progress(long now) {
        if (sent && !fallback) deadline = Math.max(deadline, now + receiptWait);
    }

    boolean usesRelay() {
        return fallback;
    }

    boolean sentDirectly() {
        return sent;
    }
}
