package com.closecells.app;

import org.junit.Test;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

public final class DirectDeliveryTest {
    @Test public void setupTimeoutPermitsHttpsAndDoesNotRetryDirect() {
        DirectDelivery attempt = new DirectDelivery(100);
        assertFalse(attempt.update(100, () -> false));
        assertFalse(attempt.update(100 + DirectDelivery.CONNECT_MS - 1, () -> false));
        assertFalse(attempt.usesRelay());
        assertTrue(attempt.update(100 + DirectDelivery.CONNECT_MS, () -> {
            fail("Direct delivery was attempted after the deadline");
            return true;
        }));
        assertTrue(attempt.usesRelay());
        assertTrue(attempt.update(100 + DirectDelivery.CONNECT_MS + 5000, () -> true));
    }

    @Test public void successfulDirectSendWaitsForReceiptBeforePermittingHttps() {
        DirectDelivery attempt = new DirectDelivery(0);
        AtomicInteger directSends = new AtomicInteger();
        assertFalse(attempt.update(12_000, () -> directSends.incrementAndGet() == 1));
        assertFalse(attempt.update(12_000 + DirectDelivery.RECEIPT_MS - 1,
                () -> directSends.incrementAndGet() == 1));
        assertEquals(1, directSends.get());
        assertTrue(attempt.update(12_000 + DirectDelivery.RECEIPT_MS,
                () -> directSends.incrementAndGet() == 1));
        assertEquals(1, directSends.get());
    }
}
