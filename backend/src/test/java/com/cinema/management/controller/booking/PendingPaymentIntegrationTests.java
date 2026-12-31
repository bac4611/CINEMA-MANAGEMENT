package com.cinema.management.controller.booking;

import com.cinema.management.model.entity.account.User;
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
import java.util.UUID;
import java.util.concurrent.*;

import static com.cinema.management.service.booking.BookingFixture.session;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** An unpaid order belongs to the account: any session of its owner can go on paying it, and nobody else's can. */
// H2's regular mode accepts multiple NULL bank transaction IDs, like the filtered unique index
// UX_PaymentIntents_SePayTransactionID in database.sql. H2's MSSQLServer mode allows only one.
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:pending_payment;DB_CLOSE_DELAY=-1")
class PendingPaymentIntegrationTests {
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
    void anotherDeviceSeesTheOrderAndGoesOnPayingTheSameOne() throws Exception {
        String reference = f.startPayment(f.customer);
        UUID holdId = f.one("select h.bookingHoldId from BookingHold h where h.status = 'PaymentPending'", UUID.class);
        Instant expiry = f.hold(holdId).getExpiresAtUtc();
        var phone = session(f.customer);

        mvc.perform(as(f.customer, phone, get("/booking/pending-payment"))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(jsonPath("$.paymentReference").value(reference))
                .andExpect(jsonPath("$.movieTitle").value("Phim A")).andExpect(jsonPath("$.roomName").value("IMAX 3"))
                .andExpect(jsonPath("$.format").value("IMAX")).andExpect(jsonPath("$.time").value("18:00"))
                .andExpect(jsonPath("$.seats", contains("A1", "A2")))
                .andExpect(jsonPath("$.combos[0].quantity").value(2)).andExpect(jsonPath("$.totalAmount").value(240000))
                .andExpect(jsonPath("$.remainingMillis", allOf(greaterThan(500_000), lessThanOrEqualTo(600_000))))
                .andExpect(jsonPath("$.underReview").value(false));

        for (int i = 0; i < 3; i++) {
            resume(f.customer, phone, reference).andExpect(redirectedUrl("/booking/payment"));
            mvc.perform(as(f.customer, phone, get("/booking/payment"))).andExpect(status().isOk())
                    .andExpect(content().string(containsString(reference)));
        }
        assertEquals(holdId.toString(), phone.getAttribute("BookingHoldId"));
        assertEquals(1L, f.one("select count(p) from PaymentIntent p", Long.class));
        assertEquals(1L, f.one("select count(h) from BookingHold h", Long.class));
        assertEquals(2L, f.one("select count(h) from BookingSeatHold h", Long.class));
        assertEquals(2, f.reservedCombos());
        assertEquals(expiry, f.hold(holdId).getExpiresAtUtc(), "Going on with an order never gives it more time");
    }

    @Test
    void thePaymentPageAloneFindsTheOrderAfterANewSignIn() throws Exception {
        String reference = f.startPayment(f.customer);
        mvc.perform(as(f.customer, session(f.customer), get("/booking/payment"))).andExpect(status().isOk())
                .andExpect(content().string(containsString(reference)));
        mvc.perform(as(f.other, session(f.other), get("/booking/payment"))).andExpect(redirectedUrl("/booking/checkout"));
    }

    @Test
    void anExpiredOrderGivesItsSeatsBackInsteadOfBeingResumed() throws Exception {
        String reference = f.startPayment(f.customer);
        f.expire(f.one("select h.bookingHoldId from BookingHold h", UUID.class));
        mvc.perform(as(f.customer, session(f.customer), get("/booking/pending-payment"))).andExpect(status().isNoContent());
        resume(f.customer, session(f.customer), reference).andExpect(redirectedUrl("/account/profile"))
                .andExpect(flash().attribute("pendingPaymentError", containsString("hết hạn")));
        assertReleased("Expired");
    }

    @Test
    void aPaidOrderLeadsToItsTicketsAndCannotBeCancelled() throws Exception {
        String reference = f.startPayment(f.customer);
        assertEquals(Status.SUCCESS, f.pay(reference, 240000).status());
        int bookingId = f.one("select b.bookingId from Booking b", Integer.class);
        for (String action : new String[]{"/booking/resume-payment", "/booking/cancel-payment"}) {
            mvc.perform(as(f.customer, session(f.customer), post(action).with(csrf()).param("paymentReference", reference)))
                    .andExpect(redirectedUrl("/booking/payment-success?bookingId=" + bookingId));
        }
        assertEquals(2L, f.one("select count(t) from Ticket t", Long.class));
        assertEquals(Status.CONFLICT, f.service.cancelBooking(f.customer.getUserId(),
                f.one("select h.bookingHoldId from BookingHold h", UUID.class)).status());
        assertEquals(2L, f.one("select count(t) from Ticket t", Long.class));
    }

    @Test
    void anotherAccountCanNeitherSeeResumeNorCancelTheOrder() throws Exception {
        String reference = f.startPayment(f.customer);
        UUID holdId = f.one("select h.bookingHoldId from BookingHold h", UUID.class);
        mvc.perform(as(f.other, session(f.other), get("/booking/pending-payment"))).andExpect(status().isNoContent());
        for (String action : new String[]{"/booking/resume-payment", "/booking/cancel-payment"}) {
            var stranger = session(f.other);
            mvc.perform(as(f.other, stranger, post(action).with(csrf()).param("paymentReference", reference)))
                    .andExpect(redirectedUrl("/account/profile"))
                    .andExpect(flash().attribute("pendingPaymentError", containsString("Không tìm thấy")));
            assertNull(stranger.getAttribute("BookingHoldId"));
        }
        assertEquals(Status.NOT_FOUND, f.service.cancelBooking(f.other.getUserId(), holdId).status());
        assertEquals("PaymentPending", f.hold(holdId).getStatus());
        mvc.perform(get("/booking/pending-payment")).andExpect(status().isNoContent());
        mvc.perform(post("/booking/resume-payment").session(session(f.customer))
                        .with(user("a").roles("KhachHang")).param("paymentReference", reference))
                .andExpect(status().isForbidden());
    }

    @Test
    void cancellingGivesSeatsAndCombosBackOnceAndALateTransferIsKeptForStaff() throws Exception {
        String reference = f.startPayment(f.customer);
        var session = session(f.customer);
        resume(f.customer, session, reference);
        cancel(f.customer, session, reference).andExpect(flash().attribute("successMessage", containsString("Đã hủy")));
        assertNull(session.getAttribute("PaymentReference"));
        assertReleased("Cancelled");
        cancel(f.customer, session, reference).andExpect(flash().attributeExists("pendingPaymentError"));
        assertReleased("Cancelled");
        assertEquals(Status.SUCCESS, f.pay(reference, 240000).status());
        assertEquals(0L, f.one("select count(b) from Booking b", Long.class));
        assertEquals(1L, f.one("select count(p) from UnmatchedPayment p", Long.class));
    }

    @Test
    void aNewOrderAfterCancellationCannotBeAffectedByTheOldReference() {
        String old = f.startPayment(f.customer);
        int userId = f.customer.getUserId();
        assertEquals(Status.SUCCESS, f.service.cancelPayment(userId, old).status());
        String next = f.startPayment(f.customer);
        assertNotEquals(old, next);
        assertEquals(Status.EXPIRED, f.service.resumePayment(userId, old).status());
        assertEquals(Status.EXPIRED, f.service.cancelPayment(userId, old).status());
        assertEquals(next, f.service.findPendingPayment(userId).orElseThrow().paymentReference());
        assertEquals(next, f.service.resumePayment(userId, null).paymentReference());
    }

    @Test
    void anOrderWithMoneyUnderReviewSaysSoAndCannotBeCancelled() throws Exception {
        String reference = f.startPayment(f.customer);
        var original = session(f.customer);
        original.setAttribute("PaymentReference", reference);
        f.pay(reference, 200000);
        mvc.perform(as(f.customer, original, get("/booking/payment-status").param("paymentReference", reference)))
                .andExpect(jsonPath("$.status").value("Processing"));
        mvc.perform(as(f.customer, original, get("/booking/payment")))
                .andExpect(redirectedUrl("/account/profile")).andExpect(flash().attributeExists("pendingPaymentError"));
        resume(f.customer, session(f.customer), reference).andExpect(flash().attributeExists("pendingPaymentError"));
        mvc.perform(as(f.customer, session(f.customer), get("/booking/pending-payment")))
                .andExpect(jsonPath("$.underReview").value(true));
        cancel(f.customer, session(f.customer), reference)
                .andExpect(flash().attribute("pendingPaymentError", containsString("đang kiểm tra")));
        assertEquals(1L, f.one("select count(p) from PaymentIntent p where p.status = 'Pending'", Long.class));
    }

    @Test
    void paymentAndCancellationAtTheSameMomentEndInExactlyOneOfThem() throws Exception {
        for (int round = 0; round < 6; round++) {
            String reference = f.startPayment(f.customer);
            var start = new CountDownLatch(1);
            try (var pool = Executors.newFixedThreadPool(3)) {
                var paying = pool.submit(() -> { start.await(); return retry(() -> f.pay(reference, 240000)); });
                var cancelling = pool.submit(() -> { start.await(); return retry(() -> f.service.cancelPayment(f.customer.getUserId(), reference)); });
                var resuming = pool.submit(() -> { start.await(); return retry(() -> f.service.resumePayment(f.customer.getUserId(), reference)); });
                start.countDown();
                assertEquals(Status.SUCCESS, paying.get(30, TimeUnit.SECONDS).status());
                boolean cancelled = cancelling.get(30, TimeUnit.SECONDS).status() == Status.SUCCESS;
                resuming.get(30, TimeUnit.SECONDS);
                assertEquals(cancelled ? 0L : 1L, f.one("select count(b) from Booking b", Long.class));
                assertEquals(cancelled ? 1L : 0L, f.one("select count(p) from UnmatchedPayment p", Long.class));
                assertEquals(0L, f.one("select count(h) from BookingSeatHold h", Long.class));
                assertEquals(0, f.reservedCombos());
            }
            f.deleteAll();
            f = new BookingFixture(context);
        }
    }

    @Test
    void openingOtherPagesNeverCancelsTheOrder() throws Exception {
        String reference = f.startPayment(f.customer);
        var session = session(f.customer);
        for (String page : new String[]{"/home", "/movies", "/booking", "/account/profile"}) {
            mvc.perform(as(f.customer, session, get(page))).andExpect(status().isOk());
        }
        mvc.perform(as(f.customer, session, get("/booking/select-showtime").param("movieId", "" + f.otherMovie.getMovieId())))
                .andExpect(redirectedUrl("/booking/payment"));
        assertEquals(reference, session.getAttribute("PaymentReference"));
        assertEquals(1L, f.one("select count(h) from BookingHold h where h.status = 'PaymentPending'", Long.class));
    }

    @Test
    void publicPagesCarryNoOrderDataAndNoReminderForVisitors() throws Exception {
        String reference = f.startPayment(f.customer);
        for (String page : new String[]{"/home", "/movies"}) {
            mvc.perform(get(page)).andExpect(content().string(not(containsString("data-pending-payment"))));
            mvc.perform(as(f.customer, session(f.customer), get(page)))
                    .andExpect(content().string(allOf(containsString("data-pending-payment=\"notice\""), not(containsString(reference)))));
        }
        mvc.perform(as(f.customer, session(f.customer), get("/account/profile")))
                .andExpect(content().string(allOf(containsString("ĐƠN ĐANG CHỜ THANH TOÁN"), containsString("Hủy đơn này?"))));
    }

    private void assertReleased(String status) {
        assertEquals(status, f.one("select h.status from BookingHold h", String.class));
        assertEquals("Expired", f.one("select p.status from PaymentIntent p", String.class));
        assertEquals(0L, f.one("select count(h) from BookingSeatHold h", Long.class));
        assertEquals(0L, f.one("select count(h) from BookingComboHold h", Long.class));
        assertEquals(0, f.reservedCombos());
    }

    /** SePay repeats a notification and a customer presses the button again; H2 may refuse one of two competitors. */
    private static <T> T retry(Callable<T> action) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try { return action.call(); }
            catch (org.springframework.dao.DataAccessException | org.springframework.transaction.TransactionException exception) {
                if (attempt == 10) throw exception;
            }
        }
    }

    private ResultActions resume(User user, MockHttpSession session, String reference) throws Exception {
        return mvc.perform(as(user, session, post("/booking/resume-payment").with(csrf()).param("paymentReference", reference)));
    }

    private ResultActions cancel(User user, MockHttpSession session, String reference) throws Exception {
        return mvc.perform(as(user, session, post("/booking/cancel-payment").with(csrf()).param("paymentReference", reference)));
    }

    private static MockHttpServletRequestBuilder as(User user, MockHttpSession session, MockHttpServletRequestBuilder request) {
        return request.session(session).with(user(user.getEmail()).roles("KhachHang"));
    }
}
