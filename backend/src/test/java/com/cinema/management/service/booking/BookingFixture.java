package com.cinema.management.service.booking;

import com.cinema.management.model.dto.request.SePayWebhookRequest;
import com.cinema.management.model.dto.request.SelectShowtimeRequest;
import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.*;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.theater.*;
import com.cinema.management.util.Vietnam;
import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** One movie, one room with four VIP seats and two showtimes, all committed: requests run in their own transactions. */
public final class BookingFixture {
    private static final AtomicInteger NUMBER = new AtomicInteger();
    public final EntityManager em;
    public final TransactionTemplate tx;
    public final BookingService service;
    public final Movie movie;
    public final Movie otherMovie;
    public final Showtime showtime;
    public final Showtime laterShowtime;
    public final Combo combo;
    public final List<Seat> seats = new ArrayList<>();
    public final User customer;
    public final User other;

    public BookingFixture(WebApplicationContext context) {
        em = context.getBean(EntityManager.class);
        tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        service = context.getBean(BookingService.class);
        var jdbc = context.getBean(JdbcTemplate.class);
        // H2 has no ROWVERSION column.
        jdbc.execute("ALTER TABLE booking_holds ALTER COLUMN row_version SET DEFAULT SECURE_RAND(8)");
        jdbc.execute("ALTER TABLE booking_holds ALTER COLUMN row_version SET ON UPDATE SECURE_RAND(8)");
        customer = user("KhachHang");
        other = user("KhachHang");
        movie = movie("Phim A");
        otherMovie = movie("Phim B");
        combo = save(() -> { Combo c = new Combo(); c.setComboName("Combo bắp nước"); c.setComboPrice(new BigDecimal("30000")); c.setQuantity(10); return c; });
        Room room = save(() -> { Room r = new Room(); r.setRoomName("IMAX 3"); return r; });
        tx.executeWithoutResult(status -> {
            if (em.find(SeatTypePricing.class, "VIP") != null) return;
            SeatTypePricing vip = new SeatTypePricing(); vip.setSeatType("VIP"); vip.setMultiplier(new BigDecimal("1.50")); em.persist(vip);
        });
        for (int i = 1; i <= 4; i++) {
            String code = "A" + i;
            seats.add(save(() -> { Seat s = new Seat(); s.setRoom(room); s.setSeatCode(code); s.setSeatType("VIP"); return s; }));
        }
        LocalDateTime start = Vietnam.today().plusDays(1).atTime(18, 0);
        showtime = showtime(movie, room, start);
        laterShowtime = showtime(movie, room, start.plusHours(3));
    }

    public Showtime showtime(Movie target, Room room, LocalDateTime start) {
        return save(() -> {
            Showtime value = new Showtime(); value.setMovie(target); value.setRoom(room); value.setDate(start.toLocalDate());
            value.setStartTime(start); value.setEndTime(start.plusMinutes(90)); value.setBasePrice(new BigDecimal("60000"));
            return value;
        });
    }

    private Movie movie(String title) {
        return save(() -> {
            Movie value = new Movie(); value.setTitle(title); value.setDuration((short) 90);
            value.setPosterUrl("/p.png"); value.setTrailer("#"); return value;
        });
    }

    public User user(String role) {
        return save(() -> {
            User value = new User(); value.setFullName("Khách " + NUMBER.incrementAndGet()); value.setRole(role);
            value.setEmail("secret" + NUMBER.incrementAndGet() + "@example.com"); return value;
        });
    }

    public <T> T save(Supplier<T> create) {
        return tx.execute(status -> { T value = create.get(); em.persist(value); return value; });
    }

    public UUID select(User user) { return select(user, null, showtime); }

    public UUID select(User user, UUID current, Showtime target) {
        SelectShowtimeRequest request = new SelectShowtimeRequest();
        request.setMovieId(movie.getMovieId()); request.setShowtimeId(target.getShowtimeId());
        return service.selectShowtime(user.getUserId(), current, request, true).holdId();
    }

    public int seat(int index) { return seats.get(index).getSeatId(); }

    /** Seats A1 and A2 and two combos: 240,000. */
    public String startPayment(User user) { return startPayment(user, 0); }

    public String startPayment(User user, int firstSeat) {
        UUID hold = select(user);
        service.updateSeat(hold, seat(firstSeat), true);
        service.updateSeat(hold, seat(firstSeat + 1), true);
        service.updateCombo(hold, combo.getComboId(), 2);
        return service.startPayment(user.getUserId(), hold).paymentReference();
    }

    public BookingService.WebhookResult pay(String reference, long amount) {
        SePayWebhookRequest request = new SePayWebhookRequest();
        request.setId(NUMBER.incrementAndGet()); request.setTransferType("in"); request.setContent(reference);
        request.setTransferAmount(BigDecimal.valueOf(amount));
        return service.processSePayWebhook(request, "{}");
    }

    public void expire(UUID holdId) {
        Instant past = Instant.now().minusSeconds(5);
        update("update BookingHold h set h.expiresAtUtc = :past where h.bookingHoldId = :id", past, holdId);
        update("update PaymentIntent p set p.expiresAtUtc = :past where p.bookingHold.bookingHoldId = :id", past, holdId);
    }

    private void update(String query, Instant past, UUID holdId) {
        tx.executeWithoutResult(status -> em.createQuery(query).setParameter("past", past).setParameter("id", holdId).executeUpdate());
    }

    public <T> T one(String query, Class<T> type) { return tx.execute(status -> em.createQuery(query, type).getSingleResult()); }

    public BookingHold hold(UUID id) { return tx.execute(status -> em.find(BookingHold.class, id)); }

    public int reservedCombos() { return tx.execute(status -> em.find(Combo.class, combo.getComboId()).getReservedQuantity()); }

    public static MockHttpSession session(User user) {
        var session = new MockHttpSession();
        session.setAttribute("UserID", user.getUserId()); session.setAttribute("UserEmail", user.getEmail());
        session.setAttribute("UserFullName", user.getFullName()); session.setAttribute("UserRole", user.getRole());
        return session;
    }

    public void deleteAll() {
        tx.executeWithoutResult(status -> {
            for (String entity : List.of("UnmatchedPayment", "PaymentIntent", "Payment", "BookingCombo", "BookingComboHold", "BookingSeatHold",
                    "Ticket", "BookingHold", "Booking", "Combo", "Seat", "Showtime", "Room", "Movie", "User", "SeatTypePricing")) {
                em.createQuery("delete from " + entity).executeUpdate();
            }
        });
    }
}
