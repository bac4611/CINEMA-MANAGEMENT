package com.cinema.management.repository.payment.projection;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * Revenue of the payments received within one hour, and when the first of them arrived. The other values are the
 * hour as the database sees it, in UTC: they only tell the rows apart.
 */
public record HourlyRevenue(Integer utcYear, Integer utcMonth, Integer utcDay, Integer utcHour,
                            LocalDateTime firstPayment, BigDecimal revenue) {
}
