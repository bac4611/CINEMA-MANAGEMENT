package com.cinema.management.repository.theater;

import com.cinema.management.model.entity.theater.Seat;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.cinema.management.repository.booking.projection.SeatCheckData;
import com.cinema.management.repository.theater.projection.IdCount;
import com.cinema.management.repository.theater.projection.SeatLayoutData;

import java.util.*;

public interface SeatRepository extends JpaRepository<Seat, Integer> {
    @Query("""
            select new com.cinema.management.repository.theater.projection.SeatLayoutData(
                s.seatId, s.seatCode, s.seatType, p.multiplier)
            from Seat s left join s.seatTypePricing p where s.room.roomId = :roomId
            union all
            select new com.cinema.management.repository.theater.projection.SeatLayoutData(
                null, null, p.seatType, p.multiplier)
            from SeatTypePricing p
            """)
    List<SeatLayoutData> findLayoutWithPricing(@Param("roomId") Integer roomId);

    @Query("""
            select new com.cinema.management.repository.booking.projection.SeatCheckData(
                s.room.roomId, p.multiplier,
                (select count(h) from BookingSeatHold h where h.bookingHoldId = :holdId),
                (select count(t) from Ticket t where t.showtime.showtimeId = :showtimeId and t.seat.seatId = :seatId),
                holder.bookingHoldId, holderHold.status, holderHold.expiresAtUtc)
            from Seat s left join s.seatTypePricing p
            left join BookingSeatHold holder on holder.showtimeId = :showtimeId and holder.seatId = s.seatId
            left join holder.bookingHold holderHold
            where s.seatId = :seatId
            """)
    Optional<SeatCheckData> findCheckData(@Param("seatId") Integer seatId, @Param("showtimeId") Integer showtimeId,
                                          @Param("holdId") UUID holdId);

    @Query("""
            select new com.cinema.management.repository.theater.projection.IdCount(s.room.roomId, count(s))
            from Seat s where s.room.roomId in :roomIds group by s.room.roomId
            """)
    List<IdCount> countSeatsByRoomIds(@Param("roomIds") Collection<Integer> roomIds);

    List<Seat> findByRoomRoomIdOrderBySeatCode(Integer roomId);
    Optional<Seat> findByRoomRoomIdAndSeatCodeIgnoreCase(Integer roomId, String seatCode);
    List<Seat> findBySeatIdIn(Collection<Integer> seatIds);
}

