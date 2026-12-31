package com.cinema.management.service.booking;

import java.util.UUID;

/**
 * Published inside the transaction that holds, gives back or sells seats of a showtime. It only says that something
 * changed: whoever needs the new state reads it from the database after the commit.
 *
 * @param endedHoldId the hold that can no longer choose seats of this showtime, or null when it still can
 */
public record SeatsChanged(int showtimeId, UUID endedHoldId) {
}
