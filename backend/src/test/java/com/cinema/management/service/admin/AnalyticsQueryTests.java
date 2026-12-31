package com.cinema.management.service.admin;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.Booking;
import com.cinema.management.model.entity.booking.Ticket;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.payment.Payment;
import com.cinema.management.model.entity.payment.PaymentMethod;
import com.cinema.management.model.entity.theater.*;
import com.cinema.management.model.viewmodel.admin.AdminAnalyticsViewModel;
import com.cinema.management.util.Vietnam;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:analytics_queries;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        // As in production: dates are stored in UTC, whatever the time zone of the application.
        "spring.jpa.properties.hibernate.jdbc.time_zone=UTC"
})
@Transactional
class AnalyticsQueryTests {
    @Autowired private AdminService admins;
    @Autowired private EntityManager em;
    @Autowired private EntityManagerFactory emf;
    private Movie cosmos;
    private Movie other;
    private Room room;
    private User customer;
    private PaymentMethod method;
    private int number;

    @BeforeEach
    void cinema() {
        cosmos = movie("Cosmos");
        other = movie("Another");
        room = new Room(); room.setRoomName("Hall"); em.persist(room);
        SeatTypePricing price = new SeatTypePricing(); price.setSeatType("Regular"); em.persist(price);
        customer = new User(); customer.setFullName("Customer"); customer.setEmail("analytics@example.com");
        em.persist(customer);
        method = new PaymentMethod(); method.setMethodName("SePay"); em.persist(method);
    }

    @Test
    void addsUpPaidBookingsByMonthAndMovie() {
        booking("Confirmed", List.of(cosmos, cosmos), paid("2026-01-15T10:00", "100.00"));
        booking("Confirmed", List.of(other), paid("2026-01-15T10:30", "40.00"));
        // The first and last minutes of a month in Vietnam, although the server may be in another time zone.
        booking("Confirmed", List.of(cosmos), paid("2026-02-01T00:00", "200.00"));
        booking("Confirmed", List.of(cosmos), paid("2026-02-28T23:59", "50.00"));
        booking("Confirmed", List.of(other), paid("2026-03-01T00:00", "7.00"));
        booking("Cancelled", List.of(cosmos), paid("2026-02-10T10:00", "999.00"));
        booking("Confirmed", List.of(cosmos), new Paid("Failed", "2026-02-10T10:00", "999.00"));
        booking("Confirmed", List.of(cosmos));
        flush();

        var all = admins.getAnalytics(null, null);
        assertSummary(all, "397.00", 6, 5);
        assertEquals(List.of("01/2026=140.00", "02/2026=250.00", "03/2026=7.00"), timeline(all));
        assertEquals(List.of("2026-03", "2026-02", "2026-01"), all.getMonths().stream().map(m -> m.getValue()).toList());
        assertEquals(List.of("Another", "Cosmos"), all.getMovies().stream().map(m -> m.getTitle()).toList());

        var february = admins.getAnalytics("2026-02", null);
        assertSummary(february, "250.00", 2, 2);
        assertEquals("2026-02", february.getSelectedMonth());
        assertEquals(3, february.getRevenueByMonth().size(), "The timeline keeps every month");

        var movie = admins.getAnalytics("2026-01", cosmos.getMovieId());
        assertSummary(movie, "100.00", 2, 1);
        assertEquals(List.of("01/2026=100.00", "02/2026=250.00"), timeline(movie));
        assertEquals(3, movie.getMonths().size(), "Months without this movie can still be chosen");

        assertSummary(admins.getAnalytics("2026-03", cosmos.getMovieId()), "0", 0, 0);
        assertSummary(admins.getAnalytics("2020-01", null), "0", 0, 0);
        assertNull(admins.getAnalytics("nonsense", null).getSelectedMonth());
    }

    @Test
    void noSalesYet() {
        assertSummary(admins.getAnalytics(null, null), "0", 0, 0);
    }

    @Test
    void aBookingPaidTwiceCountsItsTicketsOnceInTheMonthOfTheFirstPayment() {
        booking("Confirmed", List.of(cosmos), paid("2026-01-15T10:00", "100.00"), paid("2026-02-15T10:00", "200.00"));
        flush();
        assertSummary(admins.getAnalytics(null, null), "300.00", 1, 1);
        assertSummary(admins.getAnalytics("2026-01", cosmos.getMovieId()), "100.00", 1, 1);
        assertSummary(admins.getAnalytics("2026-02", null), "200.00", 0, 1);
    }

    @Test
    void theNumberOfQueriesDoesNotGrowWithSales() {
        for (int i = 0; i < 60; i++) {
            booking("Confirmed", List.of(cosmos, other), paid("2026-01-%02dT10:00".formatted(1 + i % 28), "10.00"));
        }
        flush();
        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        assertSummary(admins.getAnalytics(null, null), "600.00", 120, 60);
        // The movie list is cached in production; without its cache it takes three more.
        assertEquals(3 + 3, stats.getPrepareStatementCount());
        assertEquals(0, stats.getEntityLoadCount(), "Nothing is loaded just to be counted");
        stats.clear();
        admins.getAnalytics("2026-01", cosmos.getMovieId());
        assertEquals(4 + 3, stats.getPrepareStatementCount());
    }

    private static void assertSummary(AdminAnalyticsViewModel result, String revenue, int tickets, int bookings) {
        assertEquals(0, new BigDecimal(revenue).compareTo(result.getTotalRevenue()), "Revenue " + result.getTotalRevenue());
        assertEquals(tickets, result.getTotalTicketsSold(), "Tickets");
        assertEquals(bookings, result.getConfirmedBookings(), "Bookings");
    }

    private static List<String> timeline(AdminAnalyticsViewModel result) {
        return result.getRevenueByMonth().stream().map(item -> item.getLabel() + "=" + item.getRevenue()).toList();
    }

    private record Paid(String status, String date, String amount) { }
    private static Paid paid(String date, String amount) { return new Paid("Success", date, amount); }

    private void booking(String status, List<Movie> movies, Paid... payments) {
        Booking booking = new Booking();
        booking.setUser(customer); booking.setBookingDate(LocalDateTime.parse("2026-01-01T00:00"));
        booking.setStatus(status); em.persist(booking);
        for (Movie movie : movies) {
            number++;
            Seat seat = new Seat(); seat.setRoom(room); seat.setSeatCode("A" + number); seat.setSeatType("Regular");
            em.persist(seat);
            Showtime showtime = new Showtime(); showtime.setMovie(movie); showtime.setRoom(room);
            showtime.setStartTime(LocalDateTime.parse("2026-01-01T10:00").plusDays(number));
            showtime.setDate(showtime.getStartTime().toLocalDate());
            showtime.setEndTime(showtime.getStartTime().plusHours(2)); showtime.setBasePrice(new BigDecimal("65000"));
            em.persist(showtime);
            Ticket ticket = new Ticket(); ticket.setBooking(booking); ticket.setShowtime(showtime);
            ticket.setSeat(seat); ticket.setTicketCode("T" + number); em.persist(ticket);
        }
        for (Paid paid : payments) {
            Payment payment = new Payment(); payment.setBooking(booking); payment.setPaymentMethod(method);
            payment.setStatus(paid.status()); payment.setPaymentDate(Vietnam.recorded(LocalDateTime.parse(paid.date())));
            payment.setAmount(new BigDecimal(paid.amount())); em.persist(payment);
        }
    }

    private Movie movie(String title) {
        Movie movie = new Movie(); movie.setTitle(title); movie.setPosterUrl("/poster.jpg");
        movie.setTrailer("https://youtu.be/test"); movie.setDuration((short) 120); em.persist(movie);
        return movie;
    }

    private void flush() { em.flush(); em.clear(); }
}
