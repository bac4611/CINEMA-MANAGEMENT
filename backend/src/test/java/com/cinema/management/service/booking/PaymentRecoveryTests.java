package com.cinema.management.service.booking;

import com.cinema.management.model.dto.request.*;
import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.*;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.payment.UnmatchedPayment;
import com.cinema.management.model.entity.payment.UnmatchedPayment.Reason;
import com.cinema.management.model.entity.theater.*;
import com.cinema.management.repository.booking.BookingHoldRepository;
import com.cinema.management.service.booking.BookingService.Status;
import com.cinema.management.service.payment.UnmatchedPaymentService;
import com.cinema.management.util.Vietnam;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** No transfer may disappear, and nobody may keep seats or combos they are not buying. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:payment_recovery;MODE=MSSQLServer;DB_CLOSE_DELAY=-1")
@Transactional
class PaymentRecoveryTests {
    @Autowired private EntityManager em;
    @Autowired private BookingService service;
    @Autowired private UnmatchedPaymentService unmatched;
    @Autowired private BookingHoldRepository holds;
    @Autowired private WebApplicationContext context;
    private User customer;
    private Movie movie;
    private Room room;
    private Showtime showtime;
    private Combo combo;
    private final List<Seat> seats = new ArrayList<>();

    @BeforeAll
    static void rowVersion(@Autowired JdbcTemplate jdbc) {
        jdbc.execute("ALTER TABLE booking_holds ALTER COLUMN row_version SET DEFAULT SECURE_RAND(8)");
        jdbc.execute("ALTER TABLE booking_holds ALTER COLUMN row_version SET ON UPDATE SECURE_RAND(8)");
    }

    @BeforeEach
    void setUp() {
        customer = user("customer@example.com");
        movie = new Movie(); movie.setTitle("Movie"); movie.setDuration((short) 90); movie.setPosterUrl("/p.png"); movie.setTrailer("#");
        em.persist(movie);
        room = new Room(); room.setRoomName("Standard"); em.persist(room);
        SeatTypePricing vip = new SeatTypePricing(); vip.setSeatType("VIP"); vip.setMultiplier(new BigDecimal("1.50")); em.persist(vip);
        for (int i = 1; i <= 3; i++) seats.add(seat(room, "A" + i));
        combo = new Combo(); combo.setComboName("Combo"); combo.setComboPrice(new BigDecimal("30000")); combo.setQuantity(10); em.persist(combo);
        showtime = showtime(room, Vietnam.today().plusDays(1).atTime(18, 0));
    }

    @Test
    void wrongAmountIsKeptAndTheCustomerCanStillPayTheRightAmount() {
        String code = startPayment(select(customer, null).holdId());
        assertEquals(Status.SUCCESS, pay(code, 1, 50000).status());
        assertKept(Reason.WRONG_AMOUNT, code, 50000);
        assertEquals(0, bookings());
        assertEquals(Status.SUCCESS, pay(code, 2, 90000).status());
        assertEquals(1, bookings());
        assertEquals(1, unmatched.countOpen());
    }

    @Test
    void latePaymentIsKeptOnceHoweverOftenSePayRepeatsIt() {
        UUID hold = select(customer, null).holdId();
        String code = startPayment(hold);
        expire(hold);
        for (int i = 0; i < 3; i++) assertEquals(Status.SUCCESS, pay(code, 1, 90000).status());
        assertKept(Reason.LATE, code, 90000);
        assertEquals(0, bookings());
    }

    @Test
    void paymentAfterCancellingIsKept() {
        UUID hold = select(customer, null).holdId();
        String code = startPayment(hold);
        assertEquals(Status.SUCCESS, service.cancelBooking(customer.getUserId(), hold).status());
        assertEquals(Status.SUCCESS, pay(code, 1, 90000).status());
        assertKept(Reason.LATE, code, 90000);
    }

    @Test
    void secondTransferForAPaidOrderIsKeptButARepeatedNotificationIsNot() {
        String code = startPayment(select(customer, null).holdId());
        pay(code, 1, 90000);
        assertEquals(Status.SUCCESS, pay(code, 1, 90000).status());
        assertEquals(0, unmatched.countOpen());
        assertEquals(Status.SUCCESS, pay(code, 2, 90000).status());
        assertKept(Reason.DUPLICATE, code, 90000);
        assertEquals(1, bookings());
    }

    @Test
    void transferWithoutAKnownCodeIsKeptAndOutgoingMoneyIsIgnored() {
        assertEquals(Status.SUCCESS, pay("ve xem phim", 1, 90000).status());
        assertKept(Reason.NO_CODE, null, 90000);
        SePayWebhookRequest out = transfer("tien dien", 2, 90000); out.setTransferType("out");
        assertEquals(Status.SUCCESS, service.processSePayWebhook(out, "{}").status());
        assertEquals(1, unmatched.countOpen());
    }

    @Test
    void cleanupGivesBackCombosAndSeatsOfAbandonedHoldsOnly() {
        UUID abandoned = select(customer, null).holdId();
        hold(abandoned, 0);
        for (int i = 0; i < 3; i++) { reset(); service.updateCombo(abandoned, combo.getComboId(), 1); }
        User other = user("other@example.com");
        UUID running = select(other, null).holdId();
        hold(running, 1);
        reset(); service.updateCombo(running, combo.getComboId(), 1);
        expire(abandoned);
        new BookingHoldCleanup(holds, service).releaseExpiredHolds();
        reset();
        assertEquals(1, em.find(Combo.class, combo.getComboId()).getReservedQuantity());
        assertEquals("Expired", em.find(BookingHold.class, abandoned).getStatus());
        assertEquals("Pending", em.find(BookingHold.class, running).getStatus());
        assertEquals(List.of(seats.get(1).getSeatId()), em.createQuery("select h.seatId from BookingSeatHold h", Integer.class).getResultList());
    }

    @Test
    void startingInAnotherBrowserGoesOnWithTheSeatsOfTheFirst() {
        UUID first = select(customer, null).holdId();
        hold(first, 0);
        assertEquals(first, select(customer, null).holdId(), "One hold for each customer, however many browsers");
        reset();
        assertEquals("Pending", em.find(BookingHold.class, first).getStatus());
        assertEquals(1L, em.createQuery("select count(h) from BookingHold h", Long.class).getSingleResult());
        assertEquals(1L, em.createQuery("select count(h) from BookingSeatHold h", Long.class).getSingleResult());
    }

    @Test
    void holdBeingPaidIsNeverCancelledByAnotherBrowser() {
        UUID paying = select(customer, null).holdId();
        String code = startPayment(paying);
        var selected = select(customer, null);
        assertEquals(Status.PAYMENT_PENDING, selected.status());
        assertEquals(code, selected.paymentReference());
        assertEquals(paying, selected.holdId());
        reset();
        var prepared = service.prepareShowtime(customer.getUserId(), movie.getMovieId(), null);
        assertEquals(Status.PAYMENT_PENDING, prepared.status());
        assertEquals(paying, prepared.holdId());
        pay(code, 1, 90000);
        assertEquals(1, bookings());
        assertEquals(Status.SUCCESS, select(customer, null).status());
    }

    @Test
    void staffSettleAPaymentOnceAndCustomersCannotSeeThePage() throws Exception {
        String code = startPayment(select(customer, null).holdId());
        pay(code, 1, 50000);
        pay("<b>khong ma</b>", 2, 70000);
        User staff = user("staff@example.com"); staff.setFullName("Nhân viên Lan");
        reset();
        var mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        mvc.perform(get("/staff/payments").with(as("KhachHang"))).andExpect(status().isForbidden());
        String page = mvc.perform(get("/staff/payments").with(as("Staff"))).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("50.000 ₫"), containsString("Sai số tiền"), containsString("customer@example.com"),
                        containsString("ghế A1"), containsString("&lt;b&gt;khong ma"), not(containsString("<b>khong ma")), containsString("Không có mã đơn"))))
                .andReturn().getResponse().getContentAsString();
        assertEquals(2, page.split("action=\"/staff/resolve-payment\"", -1).length - 1);
        mvc.perform(get("/staff/payments/open-count").with(as("Staff"))).andExpect(jsonPath("$.count").value(2));
        int id = unmatched.findOpen().getFirst().getUnmatchedPaymentId();
        var settle = post("/staff/resolve-payment").param("id", "" + id).param("note", " Đã hoàn tiền ").sessionAttr("UserID", staff.getUserId());
        mvc.perform(settle.with(as("Staff"))).andExpect(status().isForbidden());
        mvc.perform(post("/staff/resolve-payment").param("id", "" + id).param("note", "  ").sessionAttr("UserID", staff.getUserId())
                .with(as("Staff")).with(csrf())).andExpect(flash().attributeExists("alertError"));
        mvc.perform(post("/staff/resolve-payment").param("id", "" + id).param("note", " Đã hoàn tiền ").sessionAttr("UserID", staff.getUserId())
                .with(as("Staff")).with(csrf())).andExpect(flash().attributeExists("alertSuccess"));
        assertFalse(unmatched.resolve(id, staff.getUserId(), "Ghi đè"));
        reset();
        assertEquals(1, unmatched.countOpen());
        mvc.perform(get("/staff/payments").with(as("Staff")))
                .andExpect(content().string(allOf(containsString("Đã hoàn tiền"), containsString("Nhân viên Lan"), not(containsString("Ghi đè")))));
    }

    private void assertKept(Reason reason, String code, long amount) {
        reset();
        List<UnmatchedPayment> open = unmatched.findOpen();
        assertEquals(1, open.size());
        assertEquals(reason, open.getFirst().getReason());
        assertEquals(0, BigDecimal.valueOf(amount).compareTo(open.getFirst().getAmount()));
        assertEquals(code, open.getFirst().getPaymentIntent() == null ? null : open.getFirst().getPaymentIntent().getPaymentReference());
        reset();
    }

    private BookingService.ShowtimeSelectionResult select(User user, UUID currentHold) {
        reset();
        SelectShowtimeRequest request = new SelectShowtimeRequest();
        request.setMovieId(movie.getMovieId()); request.setShowtimeId(showtime.getShowtimeId());
        var result = service.selectShowtime(user.getUserId(), currentHold, request, true);
        reset();
        return result;
    }

    private void hold(UUID holdId, int seat) {
        assertEquals(Status.SUCCESS, service.updateSeat(holdId, seats.get(seat).getSeatId(), true).status());
        reset();
    }

    private String startPayment(UUID holdId) {
        hold(holdId, 0);
        String code = service.startPayment(customer.getUserId(), holdId).paymentReference();
        reset();
        return code;
    }

    private void expire(UUID holdId) {
        Instant past = Instant.now().minusSeconds(120);
        em.createQuery("update BookingHold h set h.expiresAtUtc = :past where h.bookingHoldId = :id").setParameter("past", past).setParameter("id", holdId).executeUpdate();
        em.createQuery("update PaymentIntent p set p.expiresAtUtc = :past where p.bookingHold.bookingHoldId = :id").setParameter("past", past).setParameter("id", holdId).executeUpdate();
        reset();
    }

    private SePayWebhookRequest transfer(String content, long id, long amount) {
        SePayWebhookRequest request = new SePayWebhookRequest();
        request.setId(id); request.setTransferType("in"); request.setContent(content); request.setTransferAmount(BigDecimal.valueOf(amount));
        return request;
    }

    private BookingService.WebhookResult pay(String content, long id, long amount) {
        reset();
        var result = service.processSePayWebhook(transfer(content, id, amount), "{}");
        reset();
        return result;
    }

    private static RequestPostProcessor as(String role) { return SecurityMockMvcRequestPostProcessors.user("someone").roles(role); }

    private long bookings() { return em.createQuery("select count(b) from Booking b", Long.class).getSingleResult(); }

    private Showtime showtime(Room target, LocalDateTime start) {
        Showtime value = new Showtime(); value.setMovie(movie); value.setRoom(target); value.setDate(start.toLocalDate());
        value.setStartTime(start); value.setEndTime(start.plusMinutes(90)); value.setBasePrice(new BigDecimal("60000"));
        em.persist(value); return value;
    }

    private Seat seat(Room target, String code) {
        Seat value = new Seat(); value.setRoom(target); value.setSeatCode(code); value.setSeatType("VIP"); em.persist(value); return value;
    }

    private User user(String email) {
        User value = new User(); value.setFullName("Customer"); value.setEmail(email); value.setRole("KhachHang"); em.persist(value); return value;
    }

    private void reset() { em.flush(); em.clear(); }
}
