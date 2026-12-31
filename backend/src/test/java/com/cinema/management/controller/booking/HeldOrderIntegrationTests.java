package com.cinema.management.controller.booking;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.BookingHold;
import com.cinema.management.model.entity.payment.PaymentIntent;
import com.cinema.management.service.booking.BookingFixture;
import com.cinema.management.service.booking.BookingService.Status;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;

import static com.cinema.management.service.booking.BookingFixture.session;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Seats that are held but not ordered yet stay within reach after a reload, a new session or on another device. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:held_order;MODE=MSSQLServer;DB_CLOSE_DELAY=-1")
class HeldOrderIntegrationTests {
    @Autowired private WebApplicationContext context;
    private BookingFixture f;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        f = new BookingFixture(context);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @AfterEach
    void cleanUp() { f.deleteAll(); }

    @Test
    void heldSeatsAreOfferedInANewSessionAndLeadBackToTheSameOrder() throws Exception {
        UUID hold = holdTwoSeats(f.customer);
        Instant expiry = f.hold(hold).getExpiresAtUtc();
        var session = session(f.customer);

        mvc.perform(as(f.customer, session, get("/booking/pending-payment"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentReference").doesNotExist())
                .andExpect(jsonPath("$.holdId").value(hold.toString()))
                .andExpect(jsonPath("$.movieTitle").value("Phim A")).andExpect(jsonPath("$.roomName").value("IMAX 3"))
                .andExpect(jsonPath("$.seats", contains("A1", "A2"))).andExpect(jsonPath("$.combos[0].quantity").value(2))
                .andExpect(jsonPath("$.totalAmount").value(240000)).andExpect(jsonPath("$.underReview").value(false))
                .andExpect(jsonPath("$.remainingMillis", allOf(greaterThan(500_000), lessThanOrEqualTo(600_000))));

        resume(f.customer, session, hold).andExpect(redirectedUrl("/booking/checkout"));
        mvc.perform(as(f.customer, session, get("/booking/checkout"))).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString(">A1<"), containsString(">A2<"), containsString("240.000 ₫"))));
        mvc.perform(as(f.customer, session, post("/booking/hold-seat").with(csrf()).param("select", "true")
                        .param("seatId", "" + f.seat(2)).param("showtimeId", "" + f.showtime.getShowtimeId())))
                .andExpect(status().isOk());
        assertEquals(expiry, f.hold(hold).getExpiresAtUtc(), "Coming back never gives more time");
        assertEquals(1L, f.one("select count(h) from BookingHold h", Long.class));
    }

    @Test
    void aStartedPaymentComesBeforeHeldSeatsAndKeepsItsReference() throws Exception {
        String reference = f.startPayment(f.customer);
        mvc.perform(as(f.customer, session(f.customer), get("/booking/pending-payment"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.paymentReference").value(reference)).andExpect(jsonPath("$.holdId").doesNotExist());
        UUID hold = f.one("select h.bookingHoldId from BookingHold h", UUID.class);
        resume(f.customer, session(f.customer), hold).andExpect(redirectedUrl("/booking/payment"));
    }

    @Test
    void nothingIsOfferedWithoutSeatsAfterTheEndOrToSomeoneElse() throws Exception {
        UUID hold = f.select(f.customer);
        expectNothing(f.customer);
        f.service.updateSeat(hold, f.seat(0), true);
        expectNothing(f.other);
        resume(f.other, session(f.other), hold).andExpect(redirectedUrl("/account/profile"));
        cancel(f.other, session(f.other), hold).andExpect(redirectedUrl("/account/profile"));
        assertEquals("Pending", f.hold(hold).getStatus());
        f.expire(hold);
        expectNothing(f.customer);
        resume(f.customer, session(f.customer), hold).andExpect(redirectedUrl("/account/profile"))
                .andExpect(flash().attribute("pendingPaymentError", containsString("hết hạn")));
        for (String path : List.of("/booking/resume-hold", "/booking/cancel-hold")) {
            mvc.perform(post(path).with(csrf()).param("holdId", hold.toString())).andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrlPattern("/**/account/login*"));
            mvc.perform(as(f.customer, session(f.customer), post(path).param("holdId", hold.toString())))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void cancellingGivesSeatsAndCombosBackAndClearsTheSession() throws Exception {
        UUID hold = holdTwoSeats(f.customer);
        var session = session(f.customer);
        resume(f.customer, session, hold);
        cancel(f.customer, session, hold).andExpect(redirectedUrl("/account/profile"))
                .andExpect(flash().attribute("successMessage", containsString("Đã hủy đơn")));
        assertEquals("Cancelled", f.hold(hold).getStatus());
        assertEquals(0L, f.one("select count(h) from BookingSeatHold h", Long.class));
        assertEquals(0, f.reservedCombos());
        assertNull(session.getAttribute("BookingHoldId"));
        expectNothing(f.customer);
    }

    @Test
    void theSameShowtimeChosenInANewSessionKeepsTheSeatsAndAnotherOneReleasesThem() {
        UUID hold = holdTwoSeats(f.customer);
        assertEquals(hold, f.select(f.customer), "The seats are still theirs");
        assertEquals(2L, f.one("select count(h) from BookingSeatHold h", Long.class));
        assertEquals(hold, f.service.prepareShowtime(f.customer.getUserId(), f.movie.getMovieId(), null).holdId());

        UUID later = f.select(f.customer, null, f.laterShowtime);
        assertNotEquals(hold, later);
        assertEquals("Cancelled", f.hold(hold).getStatus());
        assertEquals(0L, f.one("select count(h) from BookingSeatHold h", Long.class));
        assertEquals(0, f.reservedCombos());
    }

    @Test
    void twoBrowsersAtOnceStillShareOneHold() throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 5; i++) {
                var start = new CountDownLatch(1);
                Callable<UUID> choose = () -> { start.await(); return attempt(() -> f.select(f.customer)); };
                var first = pool.submit(choose);
                var second = pool.submit(choose);
                start.countDown();
                first.get(20, TimeUnit.SECONDS);
                second.get(20, TimeUnit.SECONDS);
                assertTrue(f.one("select count(h) from BookingHold h where h.status = 'Pending'", Long.class) >= 1);
                f.tx.executeWithoutResult(s -> f.em.createQuery("delete from BookingHold").executeUpdate());
            }
        }
    }

    @Test
    void aPageOpenedAfterTheEndNeverClosesAnOrderThatWasJustPaid() {
        String reference = f.startPayment(f.customer);
        Integer booking = f.service.completeDevelopmentPayment(f.customer.getUserId(), reference).bookingId();
        f.tx.executeWithoutResult(s -> f.em.createQuery("update PaymentIntent p set p.expiresAtUtc = :past")
                .setParameter("past", Instant.now().minusSeconds(5)).executeUpdate());
        assertEquals(booking, f.service.getPaymentPage(f.customer.getUserId(), reference).bookingId());
        assertEquals(Status.SUCCESS, f.service.getPaymentStatus(f.customer.getUserId(), reference).status());
        assertEquals("Success", f.one("select p.status from PaymentIntent p", String.class));
    }

    @Test
    void anExpiredPaymentIsClosedByItsStatusCheck() {
        String reference = f.startPayment(f.customer);
        f.expire(f.one("select h.bookingHoldId from BookingHold h", UUID.class));
        assertEquals(Status.EXPIRED, f.service.getPaymentStatus(f.customer.getUserId(), reference).status());
        assertEquals("Expired", f.one("select p from PaymentIntent p", PaymentIntent.class).getStatus());
        assertEquals("Expired", f.one("select h from BookingHold h", BookingHold.class).getStatus());
        assertEquals(0, f.reservedCombos());
    }

    private UUID holdTwoSeats(User user) {
        UUID hold = f.select(user);
        f.service.updateSeat(hold, f.seat(0), true);
        f.service.updateSeat(hold, f.seat(1), true);
        f.service.updateCombo(hold, f.combo.getComboId(), 2);
        return hold;
    }

    /** H2 may refuse one of two competing transactions instead of letting it wait. */
    private static UUID attempt(Callable<UUID> action) throws Exception {
        try { return action.call(); } catch (org.springframework.dao.DataAccessException refused) { return null; }
    }

    private void expectNothing(User user) throws Exception {
        mvc.perform(as(user, session(user), get("/booking/pending-payment"))).andExpect(status().isNoContent());
    }

    private ResultActions resume(User user, MockHttpSession session, UUID hold) throws Exception {
        return mvc.perform(as(user, session, post("/booking/resume-hold").with(csrf()).param("holdId", hold.toString())));
    }

    private ResultActions cancel(User user, MockHttpSession session, UUID hold) throws Exception {
        return mvc.perform(as(user, session, post("/booking/cancel-hold").with(csrf()).param("holdId", hold.toString())));
    }

    private static MockHttpServletRequestBuilder as(User user, MockHttpSession session, MockHttpServletRequestBuilder request) {
        return request.session(session).with(user(user.getEmail()).roles("KhachHang"));
    }
}
