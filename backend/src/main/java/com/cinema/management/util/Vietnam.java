package com.cinema.management.util;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/** Dates, times and amounts as customers read them, whatever the locale and time zone of the server. */
public final class Vietnam {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final List<String> DAYS =
            List.of("Thứ Hai", "Thứ Ba", "Thứ Tư", "Thứ Năm", "Thứ Sáu", "Thứ Bảy", "Chủ Nhật");

    private Vietnam() {
    }

    public static String date(LocalDate date) {
        return DAYS.get(date.getDayOfWeek().getValue() - 1) + ", "
                + date.format(DateTimeFormatter.ofPattern("dd/MM/yyyy"));
    }

    /** For a moment recorded with LocalDateTime.now(), which uses the time zone of the server. */
    public static String moment(LocalDateTime recorded) {
        return recorded.atZone(ZoneId.systemDefault()).withZoneSameInstant(ZONE)
                .format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm"));
    }

    public static String money(BigDecimal amount) {
        return String.format(Locale.ROOT, "%,d", amount.setScale(0, RoundingMode.HALF_UP).toBigInteger())
                .replace(',', '.') + " ₫";
    }
}
