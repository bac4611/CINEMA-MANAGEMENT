package com.cinema.management.repository.booking;

import com.cinema.management.model.entity.booking.Booking;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BookingRepository extends JpaRepository<Booking, Integer> {
    /** A customer's bookings with everything the profile page shows, in one query however many there are. */
    @Query("""
            select b from Booking b
            left join fetch b.tickets t left join fetch t.seat
            left join fetch t.showtime s left join fetch s.movie
            where b.user.userId = :userId and b.status = :status
            order by b.bookingDate desc, b.bookingId desc, t.ticketId
            """)
    List<Booking> findHistory(@Param("userId") Integer userId, @Param("status") String status);

    List<Booking> findByUserUserIdOrderByBookingDateDesc(Integer userId);
    List<Booking> findByStatusOrderByBookingDateDesc(String status);

    @EntityGraph(attributePaths = {
            "user", "tickets.showtime.movie", "tickets.seat", "bookingCombos.combo", "payments"
    })
    @Query("select b from Booking b where b.bookingId = :bookingId")
    Optional<Booking> findDetailsById(@Param("bookingId") Integer bookingId);

    // One List collection per query: joining several would multiply rows (and Hibernate rejects it).
    @EntityGraph(attributePaths = {"user", "tickets.showtime.movie", "tickets.showtime.room", "tickets.seat"})
    @Query("select b from Booking b where b.bookingId = :bookingId and b.user.userId = :userId")
    Optional<Booking> findWithTicketsByIdAndUserId(@Param("bookingId") Integer bookingId,
                                               @Param("userId") Integer userId);

    @EntityGraph(attributePaths = {"bookingCombos.combo"})
    @Query("select b from Booking b where b.bookingId = :bookingId")
    Optional<Booking> findWithCombosById(@Param("bookingId") Integer bookingId);

    @EntityGraph(attributePaths = {"payments.paymentMethod"})
    @Query("select b from Booking b where b.bookingId = :bookingId")
    Optional<Booking> findWithPaymentsById(@Param("bookingId") Integer bookingId);

    long countByStatus(String status);
}

