package com.cinema.management.repository.payment;

import com.cinema.management.model.entity.payment.Payment;
import com.cinema.management.repository.payment.projection.HourlyRevenue;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;

public interface PaymentRepository extends JpaRepository<Payment, Integer> {
    List<Payment> findByBookingBookingIdOrderByPaymentDateDesc(Integer bookingId);
    List<Payment> findByStatusAndPaymentDateBetween(
            String status, LocalDateTime from, LocalDateTime to);

    /**
     * Added up per hour and not per month: dates are stored in UTC, so a month of the application can begin at
     * another hour than a month in the database.
     */
    @Query("""
            select new com.cinema.management.repository.payment.projection.HourlyRevenue(
                year(p.paymentDate), month(p.paymentDate), day(p.paymentDate), hour(p.paymentDate),
                min(p.paymentDate), sum(p.amount))
            from Payment p
            where p.status = 'Success' and p.booking.status = 'Confirmed'
              and (:movieId is null or exists (select 1 from Ticket t
                   where t.booking = p.booking and t.showtime.movie.movieId = :movieId))
            group by year(p.paymentDate), month(p.paymentDate), day(p.paymentDate), hour(p.paymentDate)
            """)
    List<HourlyRevenue> findHourlyRevenue(@Param("movieId") Integer movieId);

    @Query("""
            select count(distinct p.booking.bookingId)
            from Payment p
            where p.status = 'Success' and p.booking.status = 'Confirmed'
              and p.paymentDate >= :from and p.paymentDate < :until
              and (:movieId is null or exists (select 1 from Ticket t
                   where t.booking = p.booking and t.showtime.movie.movieId = :movieId))
            """)
    long countPaidBookings(@Param("from") LocalDateTime from, @Param("until") LocalDateTime until,
                           @Param("movieId") Integer movieId);
}

