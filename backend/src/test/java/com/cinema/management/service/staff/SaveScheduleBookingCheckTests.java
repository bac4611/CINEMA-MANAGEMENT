package com.cinema.management.service.staff;

import com.cinema.management.model.dto.request.SaveScheduleItemRequest;
import com.cinema.management.model.dto.request.SaveScheduleRequest;
import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.Booking;
import com.cinema.management.model.entity.booking.Ticket;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.theater.*;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Showtimes that customers have booked, held or are paying for must survive a schedule save. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:staff_schedule;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.naming.physical-strategy=org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Transactional
class SaveScheduleBookingCheckTests {
    private static final LocalDate DATE = LocalDate.of(2026, 11, 16);
    private static final String CANNOT_CHANGE = "Suất chiếu đã có vé nên không thể thay đổi.";
    private static final String CANNOT_REMOVE = "Không thể xóa suất chiếu đã có vé hoặc phiên đặt chỗ/thanh toán.";

    enum Claim { TICKET, BOOKING_HOLD, SEAT_HOLD, PAYMENT }

    @Autowired private EntityManager entities;
    @Autowired private StaffService staff;
    private Statistics statistics;
    private Movie movie;
    private Room room;
    private Seat seat;
    private User customer;
    private Showtime claimed;
    private Showtime free;

    @BeforeEach
    void setUp() {
        statistics = entities.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        SeatTypePricing regular = new SeatTypePricing(); regular.setSeatType("Regular"); regular.setMultiplier(BigDecimal.ONE);
        entities.persist(regular);
        movie = new Movie(); movie.setTitle("Movie"); movie.setDuration((short) 60); movie.setPosterUrl("/p.png"); movie.setTrailer("#");
        entities.persist(movie);
        room = new Room(); room.setRoomName("Standard"); entities.persist(room);
        seat = new Seat(); seat.setRoom(room); seat.setSeatCode("A1"); seat.setSeatType("Regular"); entities.persist(seat);
        customer = new User(); customer.setFullName("Customer"); customer.setEmail("customer@example.com"); entities.persist(customer);
        claimed = showtime(8);
        free = showtime(10);
    }

    @ParameterizedTest
    @EnumSource(Claim.class)
    void claimedShowtimeCannotBeMoved(Claim claim) {
        claim(claimed, claim);
        var result = save(item(claimed, "14:00"), item(free, "10:00"));
        assertConflict(CANNOT_CHANGE, result);
    }

    @ParameterizedTest
    @EnumSource(Claim.class)
    void claimedShowtimeCannotBeRemoved(Claim claim) {
        claim(claimed, claim);
        var result = save(item(free, "10:00"));
        assertConflict(CANNOT_REMOVE, result);
    }

    @ParameterizedTest
    @EnumSource(Claim.class)
    void restOfTheDayCanChangeAroundAClaimedShowtime(Claim claim) {
        claim(claimed, claim);
        Showtime unwanted = showtime(12);

        var result = save(item(claimed, "08:00"), item(free, "16:00"), item(null, "20:00"));

        assertEquals(StaffService.Status.SUCCESS, result.status());
        assertEquals(List.of(1, 2, 1), List.of(result.created(), result.updated(), result.deleted()));
        entities.flush(); entities.clear();
        assertEquals(DATE.atTime(8, 0), entities.find(Showtime.class, claimed.getShowtimeId()).getStartTime());
        assertEquals(DATE.atTime(16, 0), entities.find(Showtime.class, free.getShowtimeId()).getStartTime());
        assertNull(entities.find(Showtime.class, unwanted.getShowtimeId()));
    }

    @Test
    void unchangedShowtimesNeedNoBookingQueries() {
        // The overlapping new showtime stops each save before it writes.
        assertEquals(StaffService.Status.CONFLICT, save(item(claimed, "08:00"), item(free, "10:00"), item(null, "10:00")).status());
        long small = statistics.getPrepareStatementCount();

        List<SaveScheduleItemRequest> items = new ArrayList<>(List.of(item(claimed, "08:00"), item(free, "10:00"), item(null, "10:00")));
        for (int hour = 12; hour < 22; hour += 2) items.add(item(showtime(hour), hour + ":00"));
        assertEquals(StaffService.Status.CONFLICT, save(items.toArray(SaveScheduleItemRequest[]::new)).status());

        assertEquals(small, statistics.getPrepareStatementCount());
    }

    private void assertConflict(String message, StaffService.OperationResult result) {
        assertEquals(StaffService.Status.CONFLICT, result.status());
        assertEquals(message, result.message());
        entities.flush(); entities.clear();
        assertEquals(DATE.atTime(8, 0), entities.find(Showtime.class, claimed.getShowtimeId()).getStartTime());
        assertNotNull(entities.find(Showtime.class, free.getShowtimeId()));
    }

    private StaffService.OperationResult save(SaveScheduleItemRequest... items) {
        SaveScheduleRequest request = new SaveScheduleRequest(); request.setDate(DATE); request.setItems(List.of(items));
        entities.flush(); entities.clear(); statistics.clear();
        return staff.saveSchedule(request);
    }

    private SaveScheduleItemRequest item(Showtime showtime, String start) {
        SaveScheduleItemRequest value = new SaveScheduleItemRequest();
        value.setShowtimeId(showtime == null ? 0 : showtime.getShowtimeId());
        value.setMovieId(movie.getMovieId()); value.setRoomId(room.getRoomId()); value.setStartTime(start);
        return value;
    }

    private Showtime showtime(int hour) {
        Showtime value = new Showtime(); value.setMovie(movie); value.setRoom(room); value.setDate(DATE);
        value.setStartTime(DATE.atTime(hour, 0)); value.setEndTime(DATE.atTime(hour + 1, 0));
        entities.persist(value); return value;
    }

    private void claim(Showtime showtime, Claim claim) {
        switch (claim) {
            case TICKET -> {
                Booking booking = new Booking(); booking.setUser(customer); booking.setBookingDate(LocalDateTime.of(2026, 11, 1, 9, 0));
                entities.persist(booking);
                Ticket ticket = new Ticket(); ticket.setBooking(booking); ticket.setShowtime(showtime); ticket.setSeat(seat);
                ticket.setTicketCode("T1"); entities.persist(ticket);
            }
            case BOOKING_HOLD -> hold(showtime);
            // A hold without a showtime of its own, so that only the seat row refers to it.
            case SEAT_HOLD -> sql("insert into BookingSeatHolds (ShowtimeID, SeatID, BookingHoldID, UnitPrice) values (?, ?, ?, 0)",
                    showtime.getShowtimeId(), seat.getSeatId(), hold(null));
            case PAYMENT -> sql("insert into PaymentIntents (UserID, MovieID, ShowtimeID, PaymentReference, ExpectedAmount, Status, SelectedSeatCodes) "
                    + "values (?, ?, ?, 'REF', 0, 'Pending', 'A1')", customer.getUserId(), movie.getMovieId(), showtime.getShowtimeId());
        }
    }

    private UUID hold(Showtime showtime) {
        UUID id = UUID.randomUUID();
        if (showtime == null) sql("insert into BookingHolds (BookingHoldID, MovieID, Status, RowVersion) values (?, ?, 'Pending', X'00')", id, movie.getMovieId());
        else sql("insert into BookingHolds (BookingHoldID, MovieID, ShowtimeID, Status, RowVersion) values (?, ?, ?, 'Pending', X'00')",
                id, movie.getMovieId(), showtime.getShowtimeId());
        return id;
    }

    private void sql(String statement, Object... values) {
        entities.flush();
        var query = entities.createNativeQuery(statement);
        for (int i = 0; i < values.length; i++) query.setParameter(i + 1, values[i]);
        query.executeUpdate();
    }
}
