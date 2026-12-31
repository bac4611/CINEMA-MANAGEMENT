package com.cinema.management.repository.booking.projection;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/** What a seat click needs to know about the seat, read together after the showtime is locked. */
public record SeatCheckData(Integer roomId, BigDecimal multiplier, long seatsInHold, long ticketsSold,
                            UUID holderId, String holderStatus, Instant holderExpiresAtUtc) {
}
