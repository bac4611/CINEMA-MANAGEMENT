package com.cinema.management.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;

class VietnamTests {
    private final TimeZone original = TimeZone.getDefault();

    @AfterEach
    void restore() { TimeZone.setDefault(original); }

    @Test
    void namesEveryDayOfTheWeek() {
        assertEquals("Thứ Sáu, 01/01/2027", Vietnam.date(LocalDate.of(2027, 1, 1)));
        assertEquals("Chủ Nhật, 03/01/2027", Vietnam.date(LocalDate.of(2027, 1, 3)));
        assertEquals("Thứ Hai, 04/01/2027", Vietnam.date(LocalDate.of(2027, 1, 4)));
    }

    @Test
    void showsVietnameseTimeOnAServerInUtc() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        assertEquals("01/01/2027 00:30", Vietnam.moment(LocalDateTime.of(2026, 12, 31, 17, 30)));
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
        assertEquals("31/12/2026 17:30", Vietnam.moment(LocalDateTime.of(2026, 12, 31, 17, 30)));
    }

    @Test
    void convertsRecordedMomentsBothWays() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        LocalDateTime midnight = LocalDateTime.of(2027, 1, 1, 0, 0), recorded = LocalDateTime.of(2026, 12, 31, 17, 0);
        assertEquals(midnight, Vietnam.of(recorded));
        assertEquals(recorded, Vietnam.recorded(midnight));
        assertEquals("01/01/2027 00:00", Vietnam.utcMoment(recorded));
        assertEquals("01/01/2027 00:00", Vietnam.moment(recorded.toInstant(java.time.ZoneOffset.UTC)));
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Ho_Chi_Minh"));
        assertEquals(midnight, Vietnam.of(midnight));
        assertEquals("01/01/2027 00:00", Vietnam.utcMoment(recorded));
    }

    @Test
    void theCurrentTimeDoesNotDependOnTheServer() {
        for (String zone : java.util.List.of("UTC", "Pacific/Honolulu", "Pacific/Kiritimati")) {
            TimeZone.setDefault(TimeZone.getTimeZone(zone));
            var expected = java.time.ZonedDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).toLocalDateTime();
            org.junit.jupiter.api.Assertions.assertTrue(
                    java.time.Duration.between(expected, Vietnam.now()).abs().toSeconds() < 5, zone);
        }
    }

    @Test
    void writesAmountsWithDots() {
        assertEquals("1.215.000 ₫", Vietnam.money(new BigDecimal("1215000.00")));
        assertEquals("0 ₫", Vietnam.money(BigDecimal.ZERO));
    }
}
