package com.cinema.management.service.account;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.*;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.theater.*;
import com.cinema.management.util.Vietnam;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

/** The live database is a long round trip away, so the profile must not query once per booking or ticket. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:profile_queries;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
class ProfileQueryTests {
    @Autowired AccountService accounts;
    @Autowired EntityManager em;
    @Autowired PlatformTransactionManager transactions;
    @Autowired WebApplicationContext context;

    @Test
    void profileShowsEveryBookingWithTwoQueries() throws Exception {
        int[] ids = new int[2];
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            User customer = person("customer"), other = person("other");
            Room room = new Room(); room.setRoomName("Hall"); em.persist(room);
            SeatTypePricing vip = new SeatTypePricing(); vip.setSeatType("VIP"); vip.setMultiplier(BigDecimal.ONE); em.persist(vip);
            for (int b = 1; b <= 6; b++) {
                Movie movie = new Movie(); movie.setTitle("Movie " + b); movie.setDuration((short) 90);
                movie.setPosterUrl("/p.png"); movie.setTrailer("#"); em.persist(movie);
                LocalDateTime start = Vietnam.today().plusDays(b).atTime(18, 0);
                Showtime show = new Showtime(); show.setMovie(movie); show.setRoom(room); show.setDate(start.toLocalDate());
                show.setStartTime(start); show.setEndTime(start.plusHours(2)); show.setBasePrice(BigDecimal.TEN); em.persist(show);
                Booking booking = booking(customer, b, "Confirmed");
                for (int t = 1; t <= 3; t++) {
                    Seat seat = new Seat(); seat.setRoom(room); seat.setSeatCode("S" + b + t); seat.setSeatType("VIP"); em.persist(seat);
                    Ticket ticket = new Ticket(); ticket.setBooking(booking); ticket.setShowtime(show); ticket.setSeat(seat);
                    ticket.setTicketCode("T" + b + t); em.persist(ticket);
                }
            }
            booking(customer, 7, "Confirmed"); // an old booking without tickets is still listed
            booking(customer, 8, "Cancelled");
            booking(other, 9, "Confirmed");
            ids[0] = customer.getUserId(); ids[1] = other.getUserId();
        });
        var statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        statistics.clear();
        var bookings = accounts.loadProfile(ids[0]).orElseThrow().bookings();
        assertEquals(2, statistics.getPrepareStatementCount(), "The customer, then all bookings at once");
        assertEquals(7, bookings.size());
        assertTrue(bookings.getFirst().getTickets().isEmpty());
        assertEquals("Movie 6", bookings.get(1).getTickets().getFirst().getShowtime().getMovie().getTitle());
        assertEquals(List.of("S61", "S62", "S63"),
                bookings.get(1).getTickets().stream().map(ticket -> ticket.getSeat().getSeatCode()).toList());
        assertEquals("Movie 1", bookings.getLast().getTickets().getFirst().getShowtime().getMovie().getTitle());
        assertEquals(1, accounts.loadProfile(ids[1]).orElseThrow().bookings().size());

        statistics.clear();
        String html = webAppContextSetup(context).apply(springSecurity()).build()
                .perform(get("/account/profile").with(user("customer@example.com").roles("KhachHang")).sessionAttr("UserID", ids[0]))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(3, statistics.getPrepareStatementCount(), "The page itself only reads the choice about advertising");
        for (int b = 1; b <= 6; b++) assertTrue(html.contains("Movie " + b) && html.contains("S" + b + "3"), "Booking " + b);
    }

    private User person(String name) {
        User user = new User(); user.setFullName(name); user.setEmail(name + "@example.com"); user.setRole("KhachHang");
        user.setPhoneNumber("09" + name.length()); em.persist(user); return user;
    }

    private Booking booking(User owner, int day, String status) {
        Booking booking = new Booking(); booking.setUser(owner); booking.setBookingDate(LocalDateTime.of(2026, 12, day, 9, 0));
        booking.setTotalAmount(BigDecimal.TEN); booking.setStatus(status); em.persist(booking); return booking;
    }
}
