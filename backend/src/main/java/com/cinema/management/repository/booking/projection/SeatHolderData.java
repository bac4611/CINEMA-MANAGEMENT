package com.cinema.management.repository.booking.projection;

import java.time.Instant;
import java.util.UUID;

/** A seat nobody else can take: sold when it has no hold, otherwise held until the given time. */
public record SeatHolderData(Integer seatId, UUID bookingHoldId, Instant expiresAtUtc) {
    public boolean sold() { return bookingHoldId == null; }
}
