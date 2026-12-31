package com.cinema.management.model.dto.response;

import com.cinema.management.repository.booking.projection.SeatHolderData;

import java.util.List;
import java.util.HashSet;
import java.util.UUID;

/**
 * Seat ids of a showtime that are not free, as one customer may see them: nothing here says who holds the others.
 * Every seat that is in none of the lists is free.
 */
public record SeatStates(List<Integer> sold, List<Integer> held, List<Integer> mine) {
    public static SeatStates of(List<SeatHolderData> holders, UUID ownHoldId) {
        List<Integer> sold = holders.stream().filter(SeatHolderData::sold).map(SeatHolderData::seatId).sorted().toList();
        var soldIds = new HashSet<>(sold);
        return new SeatStates(sold,
                holders.stream().filter(seat -> !seat.sold() && !seat.bookingHoldId().equals(ownHoldId))
                        .map(SeatHolderData::seatId).filter(id -> !soldIds.contains(id)).sorted().toList(),
                holders.stream().filter(seat -> !seat.sold() && seat.bookingHoldId().equals(ownHoldId))
                        .map(SeatHolderData::seatId).filter(id -> !soldIds.contains(id)).sorted().toList());
    }
}
