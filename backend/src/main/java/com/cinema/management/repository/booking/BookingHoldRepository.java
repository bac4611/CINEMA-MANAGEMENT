package com.cinema.management.repository.booking;

import com.cinema.management.model.entity.booking.BookingHold;
import com.cinema.management.repository.booking.projection.HoldSeatCount;
import com.cinema.management.repository.booking.projection.SeatWatchData;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import org.springframework.data.domain.Limit;

import java.time.Instant;
import java.util.*;

public interface BookingHoldRepository extends JpaRepository<BookingHold, UUID> {
    List<BookingHold> findByStatusInAndExpiresAtUtcBefore(
            Collection<String> statuses, Instant expiresAtUtc);
    List<BookingHold> findByUserUserIdAndStatusOrderByCreatedAtUtcDesc(
            Integer userId, String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select h from BookingHold h where h.bookingHoldId = :holdId")
    Optional<BookingHold> findByIdForUpdate(@Param("holdId") UUID holdId);

    /** Locks them, so that two browsers of one customer cannot both start a new hold. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select h from BookingHold h where h.user.userId = :userId
              and h.status in ('Pending', 'PaymentPending', 'Processing') and h.expiresAtUtc > :now
            """)
    List<BookingHold> findActiveByUserIdForUpdate(@Param("userId") Integer userId, @Param("now") Instant now);

    @Query("""
            select h.bookingHoldId from BookingHold h
            where h.status in ('Pending', 'PaymentPending', 'Processing') and h.expiresAtUtc < :time
            order by h.expiresAtUtc
            """)
    List<UUID> findOpenIdsExpiredBefore(@Param("time") Instant time, Limit limit);

    @EntityGraph(attributePaths = {"movie", "showtime", "showtime.room", "user"})
    @Query("select h from BookingHold h where h.bookingHoldId = :holdId")
    Optional<BookingHold> findDetailsById(@Param("holdId") UUID holdId);

    @Query("""
            select new com.cinema.management.repository.booking.projection.HoldSeatCount(h.status, h.expiresAtUtc,
                (select count(s) from BookingSeatHold s where s.bookingHoldId = h.bookingHoldId))
            from BookingHold h where h.bookingHoldId = :holdId
            """)
    Optional<HoldSeatCount> findSeatCount(@Param("holdId") UUID holdId);

    @Query("""
            select new com.cinema.management.repository.booking.projection.SeatWatchData(
                h.showtime.showtimeId, h.user.userId, h.status, h.expiresAtUtc)
            from BookingHold h where h.bookingHoldId = :holdId
            """)
    Optional<SeatWatchData> findSeatWatch(@Param("holdId") UUID holdId);

    @Query("""
            select h.bookingHoldId from BookingHold h
            where h.bookingHoldId in :ids and h.showtime.showtimeId = :showtimeId
              and h.status = 'Pending' and h.expiresAtUtc > :now
            """)
    Set<UUID> findWatchingIds(@Param("ids") Set<UUID> ids, @Param("showtimeId") int showtimeId, @Param("now") Instant now);

    @EntityGraph(attributePaths = {"movie", "showtime", "showtime.room", "seatHolds", "seatHolds.seat"})
    @Query("select h from BookingHold h where h.bookingHoldId = :holdId")
    Optional<BookingHold> findSeatSelectionById(@Param("holdId") UUID holdId);
}

