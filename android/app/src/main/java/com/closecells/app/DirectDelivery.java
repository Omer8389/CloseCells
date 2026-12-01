package com.closecells.app;

import java.util.function.BooleanSupplier;

final class DirectDelivery {
    static final long CONNECT_MS = 24_000;
    static final long RECEIPT_MS = 6_000;

    private long deadline;
    private boolean sent;
    private boolean fallback;

    DirectDelivery(long now) {
        deadline = now + CONNECT_MS;
    }

    boolean update(long now, BooleanSupplier sendDirect) {
        if (fallback || now >= deadline) {
            fallback = true;
            return true;
        }
        if (!sent && sendDirect.getAsBoolean()) {
            sent = true;
            deadline = now + RECEIPT_MS;
        }
        return false;
    }

    boolean usesRelay() {
        return fallback;
    }

    boolean sentDirectly() {
        return sent;
    }
}
