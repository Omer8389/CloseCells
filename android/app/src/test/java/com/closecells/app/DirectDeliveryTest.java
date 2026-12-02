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

    @Test public void directOnlyKeepsRetryingWithoutBecomingEligibleForHttps() {
        DirectDelivery attempt = new DirectDelivery(0);
        AtomicInteger directSends = new AtomicInteger();
        long now = DirectDelivery.CONNECT_MS + 1000;
        assertTrue(attempt.retryDirect(now, () -> directSends.incrementAndGet() > 0));
        assertFalse(attempt.retryDirect(now + DirectDelivery.RECEIPT_MS - 1,
                () -> directSends.incrementAndGet() > 0));
        assertTrue(attempt.retryDirect(now + DirectDelivery.RECEIPT_MS,
                () -> directSends.incrementAndGet() > 0));
        assertEquals(2, directSends.get());
        assertFalse(attempt.usesRelay());
    }

    @Test public void directOnlyFileWaitExtendsWhenTransferMakesProgress() {
        DirectDelivery attempt = new DirectDelivery(0, 18_000);
        assertTrue(attempt.retryDirect(0, () -> true));
        attempt.progress(17_000);
        assertFalse(attempt.retryDirect(18_000, () -> {
            fail("A growing attachment must have time to finish");
            return true;
        }));
        assertTrue(attempt.retryDirect(35_000, () -> true));
        assertFalse(attempt.usesRelay());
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
