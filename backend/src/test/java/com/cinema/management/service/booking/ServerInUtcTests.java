package com.cinema.management.service.booking;

import com.cinema.management.model.dto.request.SelectShowtimeRequest;
import com.cinema.management.model.entity.theater.Room;
import com.cinema.management.model.entity.theater.Showtime;
import com.cinema.management.service.booking.BookingService.Status;
import com.cinema.management.util.Vietnam;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** The production server runs in UTC, seven hours behind the cinema, but must stop selling when a movie starts. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:server_in_utc;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.jdbc.time_zone=UTC"
})
@DirtiesContext
class ServerInUtcTests {
    private static final TimeZone ORIGINAL = TimeZone.getDefault();
    @Autowired private WebApplicationContext context;
    private BookingFixture f;

    @BeforeEach
    void setUp() {
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        f = new BookingFixture(context);
    }

    @AfterEach
    void cleanUp() {
        f.deleteAll();
        TimeZone.setDefault(ORIGINAL);
    }

    @Test
    void aStartedShowtimeIsNoLongerInTheScheduleNorSoldAndTheNextOneIs() {
        Room room = f.tx.execute(status -> f.em.createQuery("select r from Room r", Room.class).getSingleResult());
        LocalDateTime now = Vietnam.now().withNano(0);
        Showtime started = f.showtime(f.movie, room, now.minusMinutes(10));
        Showtime next = f.showtime(f.movie, room, now.plusMinutes(10));
        int movie = f.movie.getMovieId();

        assertEquals(Status.INVALID, select(started), "It began ten minutes ago in Vietnam");
        assertEquals(Status.SUCCESS, select(next));

        var schedule = f.service.getSchedule(movie, null);
        assertEquals(Vietnam.today(), schedule.getToday());
        var offered = schedule.getMovies().getFirst().getShowtimes().stream().map(item -> item.getShowtimeId()).toList();
        assertFalse(offered.contains(started.getShowtimeId()));
        assertTrue(offered.contains(next.getShowtimeId()));
        assertEquals(new HashSet<>(offered), new HashSet<>(f.service.getAvailability(movie).stream()
                .map(BookingService.ShowtimeAvailability::showtimeId).toList()));
    }

    private Status select(Showtime showtime) {
        var request = new SelectShowtimeRequest();
        request.setMovieId(f.movie.getMovieId());
        request.setShowtimeId(showtime.getShowtimeId());
        return f.service.selectShowtime(f.customer.getUserId(), null, request, true).status();
    }
}
