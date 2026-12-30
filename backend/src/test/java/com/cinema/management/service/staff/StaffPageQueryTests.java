package com.cinema.management.service.staff;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.Booking;
import com.cinema.management.model.entity.booking.Ticket;
import com.cinema.management.model.entity.movie.*;
import com.cinema.management.model.entity.theater.Room;
import com.cinema.management.model.entity.theater.Seat;
import com.cinema.management.model.entity.theater.SeatTypePricing;
import com.cinema.management.model.entity.theater.Showtime;
import com.cinema.management.model.viewmodel.home.MovieViewModel;
import com.cinema.management.model.viewmodel.staff.StaffHallViewModel;
import com.cinema.management.model.viewmodel.staff.StaffRoomSummaryViewModel;
import jakarta.persistence.EntityManager;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The staff pages must not run one query per movie, room or ticket. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:staff_pages;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.properties.hibernate.generate_statistics=true"
})
@Transactional
class StaffPageQueryTests {
    @Autowired private EntityManager entities;
    @Autowired private StaffService staff;
    private Statistics statistics;

    @BeforeEach
    void setUp() {
        statistics = entities.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
        SeatTypePricing regular = new SeatTypePricing(); regular.setSeatType("Regular"); regular.setMultiplier(BigDecimal.ONE);
        entities.persist(regular);
    }

    @Test
    void schedulePageShowsEveryMovieAndRoomWithAFixedNumberOfQueries() {
        Genre drama = genre("Drama"), comedy = genre("Comedy");
        Person anna = person("Anna"), binh = person("Binh");
        Language vietnamese = new Language(); vietnamese.setLanguageName("Vietnamese"); entities.persist(vietnamese);
        Country vietnam = new Country(); vietnam.setCountryName("Vietnam"); entities.persist(vietnam);
        Movie older = movie("Older", LocalDate.of(2026, 1, 1));
        older.setLanguage(vietnamese); older.setCountry(vietnam);
        Movie newer = movie("Newer", LocalDate.of(2026, 2, 1));
        movie("Undated", null);
        link(older, drama); link(older, comedy); link(newer, comedy);
        direct(older, anna); act(older, binh); act(older, anna); act(newer, binh);
        room("Room 1", 3); room("IMAX 2", 0);

        startCounting();
        var page = staff.getSchedulePage();

        assertEquals(6, statistics.getPrepareStatementCount());
        assertEquals(List.of("Newer", "Older", "Undated"), page.getMovies().stream().map(MovieViewModel::getTitle).toList());
        MovieViewModel shown = page.getMovies().get(1);
        assertEquals("Drama, Comedy", shown.getGenre());
        assertEquals("Anna", shown.getMovieDirector());
        assertEquals("Anna, Binh", shown.getMovieCast());
        assertEquals("Vietnamese", shown.getLanguageName());
        assertEquals("Vietnam", shown.getCountryName());
        MovieViewModel undated = page.getMovies().get(2);
        assertEquals("", undated.getGenre() + undated.getMovieDirector() + undated.getMovieCast());
        assertEquals(List.of(3, 0), page.getRooms().stream().map(StaffRoomSummaryViewModel::getSeatCount).toList());
    }

    @Test
    void hallsPageCountsBookingsRatherThanTicketsWithAFixedNumberOfQueries() {
        Room busy = room("Room 1", 3); Room empty = room("Room 2", 2);
        Showtime showtime = new Showtime();
        showtime.setMovie(movie("Movie", LocalDate.of(2026, 1, 1))); showtime.setRoom(busy);
        showtime.setDate(LocalDate.of(2026, 1, 2)); showtime.setStartTime(LocalDateTime.of(2026, 1, 2, 10, 0));
        showtime.setEndTime(LocalDateTime.of(2026, 1, 2, 12, 0));
        entities.persist(showtime);
        User customer = new User(); customer.setFullName("Customer"); customer.setEmail("customer@example.com");
        entities.persist(customer);
        List<Seat> seats = entities.createQuery("select s from Seat s where s.room = :room", Seat.class)
                .setParameter("room", busy).getResultList();
        Booking pair = booking(customer), single = booking(customer);
        ticket(pair, showtime, seats.get(0)); ticket(pair, showtime, seats.get(1)); ticket(single, showtime, seats.get(2));

        startCounting();
        List<StaffHallViewModel> halls = staff.getHalls().getRooms();

        assertEquals(3, statistics.getPrepareStatementCount());
        assertEquals(List.of(busy.getRoomId(), empty.getRoomId()), halls.stream().map(StaffHallViewModel::getRoomId).toList());
        assertEquals(List.of(3, 2), halls.stream().map(StaffHallViewModel::getSeatCount).toList());
        assertEquals(List.of(2, 0), halls.stream().map(StaffHallViewModel::getReservationCount).toList());
    }

    @Test
    void pagesOpenWhenNothingHasBeenSetUp() {
        assertEquals(0, staff.getSchedulePage().getMovies().size());
        assertEquals(0, staff.getHalls().getRooms().size());
    }

    private void startCounting() {
        entities.flush(); entities.clear(); statistics.clear();
    }

    private Genre genre(String name) { Genre value = new Genre(); value.setName(name); entities.persist(value); return value; }
    private Person person(String name) { Person value = new Person(); value.setFullName(name); entities.persist(value); return value; }
    private Movie movie(String title, LocalDate release) {
        Movie value = new Movie(); value.setTitle(title); value.setReleaseDate(release); value.setDuration((short) 120);
        value.setPosterUrl("/poster.png"); value.setTrailer("#"); entities.persist(value); return value;
    }
    private void link(Movie movie, Genre genre) {
        MovieGenre value = new MovieGenre(); value.setMovieId(movie.getMovieId()); value.setGenreId(genre.getGenreId()); entities.persist(value);
    }
    private void direct(Movie movie, Person person) {
        MovieDirector value = new MovieDirector(); value.setMovieId(movie.getMovieId()); value.setPersonId(person.getPersonId()); entities.persist(value);
    }
    private void act(Movie movie, Person person) {
        MovieCast value = new MovieCast(); value.setMovieId(movie.getMovieId()); value.setPersonId(person.getPersonId()); entities.persist(value);
    }
    private Room room(String name, int seatCount) {
        Room value = new Room(); value.setRoomName(name); entities.persist(value);
        for (int i = 1; i <= seatCount; i++) {
            Seat seat = new Seat(); seat.setRoom(value); seat.setSeatCode("A" + i); seat.setSeatType("Regular"); entities.persist(seat);
        }
        return value;
    }
    private Booking booking(User user) {
        Booking value = new Booking(); value.setUser(user); value.setBookingDate(LocalDateTime.of(2026, 1, 1, 9, 0));
        entities.persist(value); return value;
    }
    private void ticket(Booking booking, Showtime showtime, Seat seat) {
        Ticket value = new Ticket(); value.setBooking(booking); value.setShowtime(showtime); value.setSeat(seat);
        value.setTicketCode(booking.getBookingId() + "-" + seat.getSeatId()); entities.persist(value);
    }
}
