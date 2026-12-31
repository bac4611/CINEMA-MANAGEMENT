package com.cinema.management.repository.booking.projection;

import java.time.Instant;

/** What decides whether a browser may follow the seats of a showtime. */
public record SeatWatchData(Integer showtimeId, Integer userId, String status, Instant expiresAtUtc) {
}
