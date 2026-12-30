package com.cinema.management.repository.booking;

import com.cinema.management.model.entity.booking.Ticket;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.cinema.management.repository.theater.projection.IdCount;

import java.util.*;

public interface TicketRepository extends JpaRepository<Ticket, Integer> {
    @Query("select t.seat.seatId from Ticket t where t.showtime.showtimeId = :showtimeId")
    Set<Integer> findSoldSeatIds(@Param("showtimeId") Integer showtimeId);

    Optional<Ticket> findByTicketCode(String ticketCode);
    boolean existsByShowtimeShowtimeIdAndSeatSeatIdIn(Integer showtimeId, Collection<Integer> seatIds);
    List<Ticket> findByBookingBookingId(Integer bookingId);
    long countByShowtimeShowtimeId(Integer showtimeId);

    @EntityGraph(attributePaths = {"booking.user", "showtime.movie", "showtime.room", "seat"})
    List<Ticket> findByShowtimeShowtimeId(Integer showtimeId);

    @Query("""
            select new com.cinema.management.repository.theater.projection.IdCount(
                t.showtime.room.roomId, count(distinct t.booking.bookingId))
            from Ticket t group by t.showtime.room.roomId
            """)
    List<IdCount> countBookingsByRoom();
}

