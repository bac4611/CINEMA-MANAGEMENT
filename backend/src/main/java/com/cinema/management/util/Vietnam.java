package com.cinema.management.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Dates, times and amounts as customers read them, whatever the locale and time zone of the server.
 * Showtimes are Vietnamese wall-clock times, so they must be compared with now() and today() of this class.
 */
public final class Vietnam {
    public static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    private static final List<String> DAYS =
            List.of("Thứ Hai", "Thứ Ba", "Thứ Tư", "Thứ Năm", "Thứ Sáu", "Thứ Bảy", "Chủ Nhật");

    private Vietnam() {
    }

    public static LocalDateTime now() { return LocalDateTime.now(ZONE); }

    public static LocalDate today() { return LocalDate.now(ZONE); }

    /** The Vietnamese time of a moment recorded with LocalDateTime.now(), which uses the time zone of the server. */
    public static LocalDateTime of(LocalDateTime recorded) {
        return recorded.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZONE).toLocalDateTime();
    }

    /** The other way round: how a moment in Vietnamese time was recorded, to look for it in the database. */
    public static LocalDateTime recorded(LocalDateTime vietnamese) {
        return vietnamese.atZone(ZONE).withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
    }

    public static String date(LocalDate date) {
        return DAYS.get(date.getDayOfWeek().getValue() - 1) + ", "
                + date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
    }

    /** For a moment recorded with LocalDateTime.now(). */
    public static String moment(LocalDateTime recorded) { return of(recorded).format(MOMENT); }

    public static String moment(Instant instant) { return instant.atZone(ZONE).format(MOMENT); }

    /** For a moment recorded in UTC, like that of a review. */
    public static String utcMoment(LocalDateTime utc) {
        return utc == null ? "" : moment(utc.toInstant(ZoneOffset.UTC));
    }

    public static String money(BigDecimal amount) {
        return String.format(Locale.ROOT, "%,d", amount.setScale(0, RoundingMode.HALF_UP).toBigInteger())
                .replace(',', '.') + " ₫";
    }
}
