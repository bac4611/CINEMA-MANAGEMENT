package com.cinema.management.service.cache.theater;

import com.cinema.management.config.cache.RedisCacheConfiguration;
import com.cinema.management.model.dto.request.*;
import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.*;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.theater.*;
import com.cinema.management.service.booking.BookingService;
import com.cinema.management.service.home.HomeService;
import com.cinema.management.service.staff.StaffService;
import com.cinema.management.util.Vietnam;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@EnabledIfEnvironmentVariable(named = "REDIS_TEST_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:theater_redis;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.naming.physical-strategy=org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "cinema.cache.schedule.enabled=true", "cinema.cache.seat-layout.enabled=true",
        "cinema.cache.redis-prefix=cinema:theater-test:v1:",
        "spring.data.redis.host=127.0.0.1", "spring.data.redis.port=${REDIS_TEST_PORT}",
        "spring.data.redis.password=", "spring.data.redis.timeout=2s"
})
class TheaterRedisIntegrationTests {
    private static final AtomicInteger DAYS = new AtomicInteger();
    @Autowired BookingService booking;
    @Autowired HomeService home;
    @Autowired StaffService staff;
    @Autowired ShowtimeCache schedules;
    @Autowired SeatLayoutCache layouts;
    @Autowired @Qualifier("bookingScheduleStore") Cache bookingStore;
    @Autowired @Qualifier("bookingDetailsStore") Cache detailsStore;
    @Autowired @Qualifier("movieScheduleStore") Cache movieStore;
    @Autowired @Qualifier("seatLayoutStore") Cache layoutStore;
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory emf;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RedisConnectionFactory redis;
    @Autowired StringRedisTemplate strings;
    @Autowired ObjectMapper json;
    @Autowired WebApplicationContext context;
    private TransactionTemplate write;
    private int movieId, roomId, showtimeId, seatId, userId;
    private String title;
    private LocalDate date;

    @BeforeAll
    static void emulateRowVersion(@Autowired JdbcTemplate jdbc) {
        jdbc.execute("ALTER TABLE BookingHolds ALTER COLUMN RowVersion SET DEFAULT SECURE_RAND(8)");
        jdbc.execute("ALTER TABLE BookingHolds ALTER COLUMN RowVersion SET ON UPDATE SECURE_RAND(8)");
    }

    @BeforeEach
    void fixture() {
        clearStores(); // fail fast when the required test Redis is unavailable
        write = new TransactionTemplate(transactions);
        date = Vietnam.today().plusDays(DAYS.incrementAndGet());
        title = "Theater " + UUID.randomUUID();
        write.executeWithoutResult(status -> {
            Movie movie = new Movie(); movie.setTitle(title); movie.setDuration((short) 100);
            movie.setPosterUrl("/poster.jpg"); movie.setTrailer("https://youtu.be/test");
            movie.setReleaseDate(Vietnam.today()); em.persist(movie); movieId = movie.getMovieId();
            Room room = new Room(); room.setRoomName("Hall " + UUID.randomUUID());
            em.persist(room); roomId = room.getRoomId();
            SeatTypePricing price = em.find(SeatTypePricing.class, "Regular");
            if (price == null) { price = new SeatTypePricing(); price.setSeatType("Regular"); em.persist(price); }
            price.setMultiplier(BigDecimal.ONE);
            Seat seat = new Seat(); seat.setRoom(room); seat.setSeatCode("A1"); seat.setSeatType("Regular");
            em.persist(seat); seatId = seat.getSeatId();
            Showtime show = new Showtime(); show.setMovie(movie); show.setRoom(room); show.setDate(date);
            show.setStartTime(date.atTime(18, 0)); show.setEndTime(show.getStartTime().plusMinutes(100));
            show.setBasePrice(new BigDecimal("65000")); em.persist(show); showtimeId = show.getShowtimeId();
            User user = new User(); user.setFullName("Tester"); user.setRole("KhachHang");
            user.setEmail(UUID.randomUUID() + "@example.com"); em.persist(user); userId = user.getUserId();
        });
    }

    @AfterEach
    void clearStores() { bookingStore.clear(); detailsStore.clear(); movieStore.clear(); layoutStore.clear(); }

    @Test
    void realBookingAndDetailPagesReuseScheduleButKeepOtherQueriesFresh() throws Exception {
        Statistics stats = stats();
        assertEquals(1, booking.getSchedule(movieId, date).getMovies().size());
        assertEquals(3, stats.getPrepareStatementCount());
        stats.clear(); booking.getSchedule(movieId, date);
        assertEquals(0, stats.getPrepareStatementCount(), "The page comes from the cache alone");
        assertEquals(1, booking.getAvailability(movieId).size());
        assertEquals(1, stats.getPrepareStatementCount(), "Only sold and held seats are read again");
        home.getMovieDetails(movieId).orElseThrow();
        stats.clear(); home.getMovieDetails(movieId).orElseThrow();
        assertEquals(1, stats.getPrepareStatementCount(), "Reviews remain fresh on a warm details page");
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();
        stats.clear();
        mvc.perform(get("/booking").param("movieId", "" + movieId)).andExpect(status().isOk());
        assertEquals(0, stats.getPrepareStatementCount());
        stats.clear();
        mvc.perform(get("/movies/details/" + movieId)).andExpect(status().isOk());
        assertEquals(1, stats.getPrepareStatementCount());
        assertTtl("booking-schedule::" + bookingKey(), 60);
        assertTtl("movie-schedule::" + movieKey(), 60);
    }

    @Test
    void cachedLayoutStillSeesNewSeatHoldsAndTheirExpirationAndLiveAvailability() {
        UUID own = hold(false);
        var stats = stats();
        assertFalse(booking.getSeatSelectionView(own).orElseThrow().getSeatChoices().getFirst().isOccupied());
        assertEquals(3, stats.getPrepareStatementCount());
        stats.clear(); booking.getSeatSelectionView(own);
        assertEquals(2, stats.getPrepareStatementCount(), "Only hold and occupied seats are queried");
        booking.getSchedule(movieId, date); // warm schedule before another customer holds the seat
        UUID other = hold(true);
        assertTrue(booking.getSeatSelectionView(own).orElseThrow().getSeatChoices().getFirst().isOccupied());
        assertEquals(0, booking.getAvailability(movieId).getFirst().remainingSeats());
        write.executeWithoutResult(status -> em.find(BookingHold.class, other)
                .setExpiresAtUtc(Instant.now().minusSeconds(10)));
        assertFalse(booking.getSeatSelectionView(own).orElseThrow().getSeatChoices().getFirst().isOccupied());
        assertEquals(1, booking.getAvailability(movieId).getFirst().remainingSeats());
        assertTtl("seat-layout::" + roomId, 900);
    }

    @Test
    void saveScheduleClearsAllFiltersAfterCommitButRollbackAndRejectedEditsKeepCache() {
        warmSchedules();
        var form = scheduleForm("19:00");
        write.executeWithoutResult(status -> {
            assertEquals(StaffService.Status.SUCCESS, staff.saveSchedule(form).status());
            assertNotNull(movieStore.get(movieKey()));
            assertEquals(date.atTime(19, 0), schedules.getMovieSchedule(movieId, Vietnam.today(),
                    Vietnam.today().plusDays(7)).getFirst().startTime());
            status.setRollbackOnly();
        });
        assertEquals(date.atTime(18, 0), schedules.getMovieSchedule(movieId, Vietnam.today(),
                Vietnam.today().plusDays(7)).getFirst().startTime());
        form.getItems().getFirst().setRoomId(-1);
        assertEquals(StaffService.Status.INVALID, staff.saveSchedule(form).status());
        assertNotNull(movieStore.get(movieKey()));
        assertEquals(StaffService.Status.SUCCESS, staff.saveSchedule(scheduleForm("19:00")).status());
        assertNull(bookingStore.get(bookingKey()));
        assertNull(bookingStore.get("all:" + Vietnam.today() + ":" + Vietnam.today().plusDays(13)));
        assertNull(movieStore.get(movieKey()));
        assertEquals("19:00", home.getMovieDetails(movieId).orElseThrow().getShowtimes().getFirst().getTime());
    }

    @Test
    void movieEditsAndDeletesInvalidateBookingMetadataAndDetailSchedules() {
        warmSchedules();
        var form = new StaffMovieRequest(); form.setMovieId(movieId); form.setTitle(title + " edited");
        form.setDuration((short) 100); form.setReleaseDate(Vietnam.today());
        assertEquals(StaffService.Status.SUCCESS, staff.updateMovie(form).status());
        assertNull(bookingStore.get(bookingKey())); assertNull(movieStore.get(movieKey()));
        assertEquals(form.getTitle(), booking.getSchedule(movieId, date).getMovieFilterTitle());
        home.getMovieDetails(movieId).orElseThrow();
        assertEquals(StaffService.Status.SUCCESS, staff.deleteMovie(movieId).status());
        assertNull(bookingStore.get(bookingKey())); assertNull(movieStore.get(movieKey()));
        assertNull(booking.getSchedule(movieId, date));
        assertTrue(home.getMovieDetails(movieId).isEmpty());
    }

    @Test
    void layoutInvalidationAfterSeatOrPricingMaintenanceReloadsOnlyAfterCommit() {
        assertEquals("A1", layouts.getLayout(roomId).stream().filter(row -> row.seatId() != null)
                .findFirst().orElseThrow().seatCode());
        write.executeWithoutResult(status -> {
            em.find(Seat.class, seatId).setSeatCode("B1"); layouts.evictAfterCommit(roomId);
            assertNotNull(layoutStore.get(roomId)); status.setRollbackOnly();
        });
        assertEquals("A1", layouts.getLayout(roomId).stream().filter(row -> row.seatId() != null)
                .findFirst().orElseThrow().seatCode());
        write.executeWithoutResult(status -> {
            em.find(Seat.class, seatId).setSeatCode("B1"); layouts.evictAfterCommit(roomId);
        });
        assertNull(layoutStore.get(roomId));
        assertEquals("B1", layouts.getLayout(roomId).stream().filter(row -> row.seatId() != null)
                .findFirst().orElseThrow().seatCode());
        write.executeWithoutResult(status -> {
            em.find(SeatTypePricing.class, "Regular").setMultiplier(new BigDecimal("1.50"));
            layouts.evictAllAfterCommit();
        });
        assertEquals(new BigDecimal("1.50"), layouts.getLayout(roomId).stream()
                .filter(row -> row.seatId() == null && row.seatType().equals("Regular"))
                .findFirst().orElseThrow().multiplier());
    }

    @Test
    void everySnapshotRoundTripsThroughRedisAndLayoutReallyExpires() throws Exception {
        var shortStore = new RedisCacheConfiguration(new com.cinema.management.service.cache.CacheRefresher(transactions, Duration.ZERO)).seatLayoutStore(redis, json, true,
                Duration.ofSeconds(1), "cinema:theater-expiry:v1:");
        shortStore.put(roomId, new SeatLayoutCache.LayoutSnapshot(layouts.getLayout(roomId)));
        assertNotNull(shortStore.get(roomId));
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (shortStore.get(roomId) != null && System.nanoTime() < deadline) Thread.sleep(25);
        assertNull(shortStore.get(roomId));
        warmSchedules(); // second read must deserialize typed records including LocalDateTime
        assertEquals(date, schedules.getMovieSchedule(movieId, Vietnam.today(), Vietnam.today().plusDays(7))
                .getFirst().date());
        assertEquals(title, booking.getSchedule(movieId, date).getMovieFilterTitle());
    }

    private UUID hold(boolean reserve) {
        return write.execute(status -> {
            BookingHold hold = new BookingHold(); hold.setBookingHoldId(UUID.randomUUID());
            hold.setMovie(em.getReference(Movie.class, movieId)); hold.setShowtime(em.getReference(Showtime.class, showtimeId));
            hold.setUser(em.getReference(User.class, userId)); hold.setCreatedAtUtc(Instant.now());
            hold.setExpiresAtUtc(Instant.now().plusSeconds(600)); em.persist(hold);
            if (reserve) {
                BookingSeatHold seat = new BookingSeatHold(); seat.setBookingHoldId(hold.getBookingHoldId());
                seat.setSeatId(seatId); seat.setShowtimeId(showtimeId); seat.setHeldAtUtc(Instant.now());
                seat.setUnitPrice(new BigDecimal("65000")); em.persist(seat);
            }
            return hold.getBookingHoldId();
        });
    }

    private void warmSchedules() {
        booking.getSchedule(movieId, date); booking.getSchedule(null, date);
        home.getMovieDetails(movieId).orElseThrow();
    }
    private String bookingKey() { return movieId + ":" + Vietnam.today() + ":" + Vietnam.today().plusDays(13); }
    private String movieKey() { return movieId + ":" + Vietnam.today() + ":" + Vietnam.today().plusDays(7); }
    private Statistics stats() {
        var stats = emf.unwrap(SessionFactory.class).getStatistics(); stats.clear(); return stats;
    }
    private void assertTtl(String suffix, int max) {
        Long ttl = strings.getExpire("cinema:theater-test:v1:" + suffix, TimeUnit.SECONDS);
        assertNotNull(ttl); assertTrue(ttl > 1800 && ttl <= max + 1800, "Kept 30 minutes longer for background refreshes");
    }
    private SaveScheduleRequest scheduleForm(String time) {
        var item = new SaveScheduleItemRequest(); item.setShowtimeId(showtimeId); item.setMovieId(movieId);
        item.setRoomId(roomId); item.setStartTime(time);
        var form = new SaveScheduleRequest(); form.setDate(date); form.setItems(List.of(item)); return form;
    }
}
