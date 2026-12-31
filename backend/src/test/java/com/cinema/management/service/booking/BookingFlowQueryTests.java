package com.cinema.management.service.booking;

import com.cinema.management.model.dto.request.SePayWebhookRequest;
import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.*;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.theater.*;
import com.cinema.management.service.booking.BookingService.Status;
import com.cinema.management.util.Vietnam;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The live database is a long round trip away, so each booking step must need few statements. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:booking_flow;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Transactional
class BookingFlowQueryTests {
    @Autowired private EntityManager em;
    @Autowired private BookingService service;
    private Statistics statistics;
    private User customer;
    private Movie movie;
    private Room room;
    private Showtime showtime;
    private final List<Seat> seats = new ArrayList<>();
    private final List<Combo> combos = new ArrayList<>();

    @BeforeAll
    static void rowVersion(@Autowired JdbcTemplate jdbc) {
        jdbc.execute("ALTER TABLE booking_holds ALTER COLUMN row_version SET DEFAULT SECURE_RAND(8)");
        jdbc.execute("ALTER TABLE booking_holds ALTER COLUMN row_version SET ON UPDATE SECURE_RAND(8)");
    }

    @BeforeEach
    void setUp() {
        statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        customer = user("customer@example.com");
        movie = new Movie(); movie.setTitle("Movie"); movie.setDuration((short) 90); movie.setPosterUrl("/p.png"); movie.setTrailer("#");
        em.persist(movie);
        room = new Room(); room.setRoomName("Standard"); em.persist(room);
        SeatTypePricing vip = new SeatTypePricing(); vip.setSeatType("VIP"); vip.setMultiplier(new BigDecimal("1.50")); em.persist(vip);
        for (int i = 1; i <= 6; i++) seats.add(seat(room, "A" + i));
        for (int i = 1; i <= 2; i++) {
            Combo combo = new Combo(); combo.setComboName("Combo " + i); combo.setComboPrice(new BigDecimal("30000"));
            combo.setQuantity(10); em.persist(combo); combos.add(combo);
        }
        showtime = showtime(room, Vietnam.today().plusDays(1).atTime(18, 0));
    }

    @Test
    void showtimePageReadsOnlyUpcomingShowtimesInOneQuery() {
        for (int day = 1; day <= 20; day++) showtime(room, Vietnam.today().minusDays(day).atTime(18, 0));
        for (int day = 2; day <= 6; day++) {
            Room other = new Room(); other.setRoomName("IMAX " + day); em.persist(other);
            showtime(other, Vietnam.today().plusDays(day).atTime(9, 0));
        }
        reset();
        var page = service.prepareShowtime(customer.getUserId(), movie.getMovieId(), null);
        em.flush();
        assertEquals(6, page.model().getShowtimeChoices().size());
        assertEquals(showtime.getShowtimeId(), page.model().getShowtimeChoices().getFirst().getShowtimeId());
        assertEquals(List.of("2D", "IMAX"), page.model().getAvailableFormats());
        assertEquals(0, statistics.getEntityStatistics(Showtime.class.getName()).getLoadCount());
        assertTrue(statistics.getPrepareStatementCount() <= 6, "Got " + statistics.getPrepareStatementCount());
    }

    @Test
    void severalPortionsOfAComboAreHeldInOneChangeWithinStockAndLimit() {
        UUID hold = hold(customer, 600), other = hold(user("other@example.com"), 600);
        int combo = combos.getFirst().getComboId();
        assertCombo(service.updateCombo(hold, combo, 4), Status.SUCCESS, 4, 10);
        assertCombo(service.updateCombo(hold, combo, 7), Status.INVALID, 4, 10);
        assertCombo(service.updateCombo(hold, combo, 0), Status.INVALID, 0, 0);
        assertCombo(service.updateCombo(hold, combo, Integer.MIN_VALUE), Status.INVALID, 0, 0);
        assertCombo(service.updateCombo(other, combo, 5), Status.SUCCESS, 5, 6);
        var refused = service.updateCombo(other, combo, 2);
        assertCombo(refused, Status.CONFLICT, 5, 6);
        assertEquals("Combo chỉ còn 6 phần.", refused.message());
        assertCombo(service.updateCombo(hold, combo, -3), Status.SUCCESS, 1, 5);
        assertCombo(service.updateCombo(hold, combo, -10), Status.SUCCESS, 0, 5);
        em.flush(); em.clear();
        assertEquals(5, em.find(Combo.class, combo).getReservedQuantity());
        assertEquals(10, em.find(Combo.class, combo).getQuantity());
    }

    private void assertCombo(BookingService.ComboHoldResult result, Status status, int quantity, int stock) {
        em.flush();
        assertEquals(List.of(status, quantity, stock), List.of(result.status(), result.quantity(), result.stockQuantity()));
    }

    @Test
    void choosingASeatNeedsFourStatementsAndKeepsThePriceOfItsType() {
        UUID hold = hold(customer, 600);
        reset();
        assertEquals(Status.SUCCESS, service.updateSeat(hold, seats.getFirst().getSeatId(), true).status());
        em.flush();
        assertEquals(4, statistics.getPrepareStatementCount(), "Hold, showtime, seat checks, insert");
        em.clear();
        assertEquals(0, new BigDecimal("90000").compareTo(heldSeats(hold).getFirst().getUnitPrice()));
    }

    @Test
    void givingASeatBackNeedsTwoStatementsAndNeverTouchesAnotherCustomersSeat() {
        UUID hold = hold(customer, 600), other = hold(user("other@example.com"), 600);
        int mine = seats.getFirst().getSeatId(), theirs = seats.get(1).getSeatId();
        reset();
        assertEquals(Status.SUCCESS, service.updateSeat(hold, mine, true).status());
        assertEquals(Status.SUCCESS, service.updateSeat(other, theirs, true).status());
        reset();
        var result = service.updateSeat(hold, mine, false);
        assertEquals(Status.SUCCESS, result.status());
        assertFalse(result.selected());
        assertEquals(2, statistics.getPrepareStatementCount(), "Hold, delete");
        service.updateSeat(hold, theirs, false);
        reset();
        assertTrue(heldSeats(hold).isEmpty());
        assertEquals(1, heldSeats(other).size());
    }

    @Test
    void seatOfAnotherRoomOrAnUnknownSeatIsRefused() {
        Room other = new Room(); other.setRoomName("Other"); em.persist(other);
        Seat elsewhere = seat(other, "A1");
        UUID hold = hold(customer, 600);
        reset();
        assertEquals(Status.INVALID, service.updateSeat(hold, elsewhere.getSeatId(), true).status());
        assertEquals(Status.INVALID, service.updateSeat(hold, Integer.MAX_VALUE, true).status());
        assertTrue(heldSeats(hold).isEmpty());
    }

    @Test
    void seatLeftBehindByAnExpiredHoldCanBeTaken() {
        UUID expired = hold(user("late@example.com"), 600), hold = hold(customer, 600);
        int seatId = seats.getFirst().getSeatId();
        reset();
        assertEquals(Status.SUCCESS, service.updateSeat(expired, seatId, true).status());
        reset();
        assertEquals(Status.CONFLICT, service.updateSeat(hold, seatId, true).status());
        assertEquals(3, statistics.getPrepareStatementCount(),
                "The other customer's running hold is not locked, so their payment cannot deadlock with this click");
        em.find(BookingHold.class, expired).setExpiresAtUtc(Instant.now().minusSeconds(5));
        reset();
        assertEquals(Status.SUCCESS, service.updateSeat(hold, seatId, true).status());
        reset();
        assertEquals(List.of(seatId), heldSeats(hold).stream().map(BookingSeatHold::getSeatId).toList());
        assertTrue(heldSeats(expired).isEmpty());
        assertEquals("Expired", em.find(BookingHold.class, expired).getStatus());
    }

    @Test
    void purchaseSellsExactlyWhatWasHeldAndTheSuccessPageNeedsThreeQueries() {
        UUID hold = holdWithSeatsAndCombos(3);
        reset();
        assertEquals(List.of("A1", "A2", "A3"), service.getCheckoutView(hold).orElseThrow().getSelectedSeats());
        assertEquals(2, statistics.getPrepareStatementCount(), "Hold with its seats, combos");
        reset();
        var payment = service.startPayment(customer.getUserId(), hold);
        assertEquals(Status.SUCCESS, payment.status());
        assertTrue(payment.paymentReference().matches("COSMOS\\d{20}"), payment.paymentReference());
        em.flush();
        assertEquals(4, statistics.getPrepareStatementCount(), "Hold, its seats and combos, new payment, hold status");
        assertEquals(payment.paymentReference(), service.startPayment(customer.getUserId(), hold).paymentReference());
        reset();
        assertEquals(Status.NOT_FOUND, service.completeDevelopmentPayment(
                user("other@example.com").getUserId(), payment.paymentReference()).status());
        reset();
        var done = service.completeDevelopmentPayment(customer.getUserId(), payment.paymentReference());
        assertEquals(Status.SUCCESS, done.status());

        reset();
        Booking booking = service.getCompletedBooking(customer.getUserId(), done.bookingId()).orElseThrow();
        assertEquals(3, statistics.getPrepareStatementCount());
        em.clear(); // Anything the page reads now must already be loaded.
        assertEquals(0, new BigDecimal("360000").compareTo(booking.getTotalAmount()));
        assertEquals(List.of("A1", "A2", "A3"), booking.getTickets().stream().map(t -> t.getSeat().getSeatCode()).sorted().toList());
        assertEquals("Movie", booking.getTickets().getFirst().getShowtime().getMovie().getTitle());
        assertEquals(List.of("Combo 1 x1", "Combo 2 x2"), booking.getBookingCombos().stream()
                .map(c -> c.getCombo().getComboName() + " x" + c.getQuantity()).sorted().toList());
        assertEquals("Development", booking.getPayments().getFirst().getPaymentMethod().getMethodName());
        assertEquals(3, statistics.getPrepareStatementCount());

        assertTrue(heldSeats(hold).isEmpty());
        assertEquals("Completed", em.find(BookingHold.class, hold).getStatus());
        Combo second = em.find(Combo.class, combos.get(1).getComboId());
        assertEquals(List.of(8, 0), List.of(second.getQuantity(), second.getReservedQuantity()));
        // Paying twice returns the same booking.
        assertEquals(done.bookingId(), service.completeDevelopmentPayment(customer.getUserId(), payment.paymentReference()).bookingId());
        assertTrue(service.getCompletedBooking(customer.getUserId() + 1000, done.bookingId()).isEmpty());
    }

    @Test
    void webhookPaymentAddsOnlyTheTicketInsertForEachExtraSeat() {
        webhookStatements(1, 0); // The first payment also creates the SePay payment method.
        long one = webhookStatements(1, 1), four = webhookStatements(4, 2);
        assertEquals(3, four - one);
    }

    @Test
    void paymentIsRefusedWhenASeatWasSoldMeanwhile() {
        UUID hold = holdWithSeatsAndCombos(2);
        var payment = service.startPayment(customer.getUserId(), hold);
        Booking other = new Booking(); other.setUser(customer); other.setBookingDate(LocalDateTime.now()); em.persist(other);
        Ticket sold = new Ticket(); sold.setBooking(other); sold.setShowtime(showtime); sold.setSeat(seats.get(1)); sold.setTicketCode("SOLD");
        em.persist(sold);
        reset();
        assertEquals(Status.CONFLICT, service.completeDevelopmentPayment(customer.getUserId(), payment.paymentReference()).status());
        reset();
        assertEquals("PaymentPending", em.find(BookingHold.class, hold).getStatus());
        assertEquals(1L, em.createQuery("select count(t) from Ticket t", Long.class).getSingleResult());
    }

    private long webhookStatements(int seatCount, int hour) {
        showtime = showtime(room, Vietnam.today().plusDays(2).atTime(10 + hour, 0));
        UUID hold = hold(customer, 600);
        for (int i = 0; i < seatCount; i++) assertEquals(Status.SUCCESS, service.updateSeat(hold, seats.get(i).getSeatId(), true).status());
        reset();
        var payment = service.startPayment(customer.getUserId(), hold);
        SePayWebhookRequest request = new SePayWebhookRequest(); request.setId(100L + hour); request.setTransferType("in");
        request.setContent(payment.paymentReference()); request.setTransferAmount(new BigDecimal(90000L * seatCount));
        reset();
        assertEquals(Status.SUCCESS, service.processSePayWebhook(request, "{}").status());
        em.flush();
        return statistics.getPrepareStatementCount();
    }

    private UUID holdWithSeatsAndCombos(int seatCount) {
        UUID hold = hold(customer, 600);
        for (int i = 0; i < seatCount; i++) assertEquals(Status.SUCCESS, service.updateSeat(hold, seats.get(i).getSeatId(), true).status());
        for (int index : new int[]{0, 1, 1}) {
            reset();
            assertEquals(Status.SUCCESS, service.updateCombo(hold, combos.get(index).getComboId(), 1).status());
        }
        return hold;
    }

    private List<BookingSeatHold> heldSeats(UUID hold) {
        return em.createQuery("select h from BookingSeatHold h where h.bookingHoldId = :id", BookingSeatHold.class)
                .setParameter("id", hold).getResultList();
    }

    private UUID hold(User user, int seconds) {
        BookingHold hold = new BookingHold(); hold.setBookingHoldId(UUID.randomUUID()); hold.setMovie(movie); hold.setShowtime(showtime);
        hold.setUser(user); hold.setCreatedAtUtc(Instant.now()); hold.setExpiresAtUtc(Instant.now().plusSeconds(seconds));
        em.persist(hold); return hold.getBookingHoldId();
    }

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

    private void reset() { em.flush(); em.clear(); statistics.clear(); }
}
