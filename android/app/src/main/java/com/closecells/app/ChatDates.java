package com.closecells.app;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

final class ChatDates {
    private static final Locale TURKISH = new Locale("tr", "TR");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMMM yyyy", TURKISH);
    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm", TURKISH);

    static LocalDate day(long millis, ZoneId zone) {
        return millis > 0 ? Instant.ofEpochMilli(millis).atZone(zone).toLocalDate() : null;
    }

    static String heading(LocalDate day, LocalDate today) {
        if (day == null) return "Tarih bilgisi yok";
        if (day.equals(today)) return "Bugün";
        if (day.equals(today.minusDays(1))) return "Dün";
        return DATE.format(day);
    }

    static String time(long millis, ZoneId zone) {
        return millis > 0 ? CLOCK.format(Instant.ofEpochMilli(millis).atZone(zone)) : "";
    }
}
