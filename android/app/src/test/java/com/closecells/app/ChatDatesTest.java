package com.closecells.app;

import org.junit.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

public final class ChatDatesTest {
    @Test public void messagesAreGroupedAtMidnightInThePhonesTimeZone() {
        ZoneId istanbul = ZoneId.of("Europe/Istanbul");
        LocalDate today = LocalDate.of(2026, 12, 3);
        long before = Instant.parse("2026-12-02T20:59:59Z").toEpochMilli();
        long after = Instant.parse("2026-12-02T21:00:00Z").toEpochMilli();
        assertEquals("Dün", ChatDates.heading(ChatDates.day(before, istanbul), today));
        assertEquals("Bugün", ChatDates.heading(ChatDates.day(after, istanbul), today));
        assertEquals("23:59", ChatDates.time(before, istanbul));
        assertEquals("00:00", ChatDates.time(after, istanbul));
    }

    @Test public void oldMessagesAndMessagesWithoutDatesHaveReadableHeadings() {
        ZoneId istanbul = ZoneId.of("Europe/Istanbul");
        LocalDate today = LocalDate.of(2026, 12, 3);
        assertEquals("30 Kasım 2026", ChatDates.heading(today.minusDays(3), today));
        assertNull(ChatDates.day(0, istanbul));
        assertEquals("Tarih bilgisi yok", ChatDates.heading(null, today));
        assertEquals("", ChatDates.time(-1, istanbul));
    }
}
