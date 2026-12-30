package com.cinema.management.repository.booking.projection;

import java.time.Instant;

public record HoldSeatCount(String status, Instant expiresAtUtc, long seats) {
}
