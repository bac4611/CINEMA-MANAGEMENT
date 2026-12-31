package com.cinema.management.repository.booking;

import com.cinema.management.model.entity.booking.BookingSeatHold;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;
import com.cinema.management.repository.theater.projection.IdCount;
import com.cinema.management.repository.booking.projection.HeldSeatData;

import java.util.*;
import java.util.UUID;

public interface BookingSeatHoldRepository
        extends JpaRepository<BookingSeatHold, BookingSeatHold.Key> {
    @Query("""
            select t.seat.seatId from Ticket t where t.showtime.showtimeId = :showtimeId
            union
            select h.seatId from BookingSeatHold h
            where h.showtimeId = :showtimeId and h.bookingHoldId <> :holdId
              and h.bookingHold.status in ('Pending', 'PaymentPending', 'Processing')
              and h.bookingHold.expiresAtUtc > CURRENT_TIMESTAMP
            """)
    Set<Integer> findOccupiedSeatIds(@Param("showtimeId") Integer showtimeId, @Param("holdId") UUID holdId);

    @Query("""
            select new com.cinema.management.repository.booking.projection.HeldSeatData(
                h.seatId, s.seatCode, s.seatType, h.unitPrice)
            from BookingSeatHold h join h.seat s
            where h.bookingHoldId = :holdId order by s.seatCode
            """)
    List<HeldSeatData> findHeldSeatData(@Param("holdId") UUID holdId);

    /** Sold and actively held seats; a showtime can appear once for each. */
    @Query("""
            select new com.cinema.management.repository.theater.projection.IdCount(t.showtime.showtimeId, count(t))
            from Ticket t where t.showtime.showtimeId in :showtimeIds group by t.showtime.showtimeId
            union all
            select new com.cinema.management.repository.theater.projection.IdCount(h.showtimeId, count(h))
            from BookingSeatHold h where h.showtimeId in :showtimeIds
              and h.bookingHold.status in ('Pending', 'PaymentPending', 'Processing')
              and h.bookingHold.expiresAtUtc > CURRENT_TIMESTAMP
            group by h.showtimeId
            """)
    List<IdCount> countTakenSeatsByShowtimeIds(@Param("showtimeIds") Collection<Integer> showtimeIds);

    boolean existsByShowtimeIdAndSeatId(Integer showtimeId, Integer seatId);
    List<BookingSeatHold> findByBookingHoldId(UUID bookingHoldId);
    /** One DELETE for the whole hold; entities already loaded in this transaction are not detached. */
    @Modifying(flushAutomatically = true)
    @Query("delete from BookingSeatHold h where h.bookingHoldId = :holdId")
    void deleteByBookingHoldId(@Param("holdId") UUID bookingHoldId);

    /** Gives back one seat, only if this hold has it. */
    @Modifying(flushAutomatically = true)
    @Query("""
            delete from BookingSeatHold h
            where h.showtimeId = :showtimeId and h.seatId = :seatId and h.bookingHoldId = :holdId
            """)
    void deleteSeat(@Param("holdId") UUID holdId, @Param("showtimeId") Integer showtimeId, @Param("seatId") Integer seatId);

    @Query("""
            select h.seatId from BookingSeatHold h
            where h.showtimeId = :showtimeId
              and h.bookingHold.status in ('Pending', 'PaymentPending', 'Processing')
              and h.bookingHold.expiresAtUtc > CURRENT_TIMESTAMP
            """)
    Set<Integer> findActiveHeldSeatIds(@Param("showtimeId") Integer showtimeId);
}

