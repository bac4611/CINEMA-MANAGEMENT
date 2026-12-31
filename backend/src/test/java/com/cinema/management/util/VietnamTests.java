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
    void writesAmountsWithDots() {
        assertEquals("1.215.000 ₫", Vietnam.money(new BigDecimal("1215000.00")));
        assertEquals("0 ₫", Vietnam.money(BigDecimal.ZERO));
    }
}
