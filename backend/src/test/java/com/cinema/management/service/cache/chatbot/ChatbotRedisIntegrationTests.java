package com.cinema.management.service.cache.chatbot;

import com.cinema.management.config.cache.RedisCacheConfiguration;
import com.cinema.management.model.dto.request.*;
import com.cinema.management.model.entity.movie.*;
import com.cinema.management.model.entity.theater.*;
import com.cinema.management.service.chatbot.ChatbotService;
import com.cinema.management.service.staff.StaffService;
import com.cinema.management.util.Vietnam;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@EnabledIfEnvironmentVariable(named = "REDIS_TEST_PORT", matches = "\\d+")
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:chatbot_redis;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.naming.physical-strategy=org.hibernate.boot.model.naming.PhysicalNamingStrategyStandardImpl",
        "spring.jpa.properties.hibernate.generate_statistics=true",
        "cinema.cache.chatbot.enabled=true", "cinema.cache.redis-prefix=cinema:chatbot-test:v1:",
        "spring.data.redis.host=127.0.0.1", "spring.data.redis.port=${REDIS_TEST_PORT}",
        "spring.data.redis.password=", "spring.data.redis.timeout=2s"
})
class ChatbotRedisIntegrationTests {
    private static final GenreRecommendationInput INPUT = new GenreRecommendationInput("kich_tinh", "ban_be", "gay_can", "T13");
    @Autowired ChatbotService chatbot;
    @Autowired ChatbotDataCache data;
    @Autowired StaffService staff;
    @Autowired @Qualifier("chatbotMoviesStore") Cache movies;
    @Autowired @Qualifier("chatbotShowtimesStore") Cache showtimes;
    @Autowired EntityManager em;
    @Autowired EntityManagerFactory emf;
    @Autowired PlatformTransactionManager transactions;
    @Autowired RedisConnectionFactory redis;
    @Autowired StringRedisTemplate strings;
    @Autowired ObjectMapper json;
    @Autowired WebApplicationContext context;
    private TransactionTemplate write;
    private int movieId, genreId, roomId, showtimeId;
    private LocalDate date;

    @BeforeEach
    void fixture() {
        movies.evict("all"); showtimes.evict("all"); // fail fast if the test Redis is unavailable
        write = new TransactionTemplate(transactions);
        date = Vietnam.today().plusDays(1);
        write.executeWithoutResult(status -> {
            for (String entity : List.of("Showtime", "MovieGenre", "MovieCast", "MovieDirector", "Movie", "Genre", "Room"))
                em.createQuery("delete from " + entity).executeUpdate();
            Genre action = new Genre(); action.setName("Hành động"); em.persist(action); genreId = action.getGenreId();
            Room room = new Room(); room.setRoomName("Standard"); em.persist(room); roomId = room.getRoomId();
            movieId = addMovie("Action movie", action, room, true).getMovieId();
            showtimeId = em.createQuery("select s.showtimeId from Showtime s where s.movie.movieId=:id", Integer.class)
                    .setParameter("id", movieId).getSingleResult();
            Genre horror = new Genre(); horror.setName("Kinh dị"); em.persist(horror);
            addMovie("Horror", horror, room, false);
        });
    }

    @AfterEach
    void cleanup() { movies.evict("all"); showtimes.evict("all"); }

    @ParameterizedTest
    @ValueSource(ints = {1, 30})
    void coldLoadUsesThreeScalarQueriesAndWarmApiRequestsUseNoSql(int movieCount) throws Exception {
        write.executeWithoutResult(status -> {
            for (int i = 1; i < movieCount; i++) addMovie("Extra " + i,
                    em.getReference(Genre.class, genreId), em.getReference(Room.class, roomId), true);
        });
        var stats = stats();
        var first = chatbot.recommend(INPUT);
        assertEquals(3, stats.getPrepareStatementCount());
        assertEquals(0, stats.getEntityLoadCount(), "No lazy movie/showtime/account entity reads");
        assertEquals(Math.min(5, movieCount), first.movies().size());
        assertEquals(movieId, first.movies().getFirst().movieId());
        assertEquals(1, first.movies().getFirst().showtimeCount());
        stats.clear(); assertEquals(first, chatbot.recommend(INPUT));
        assertEquals(0, stats.getPrepareStatementCount());
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();
        stats.clear();
        String response = mvc.perform(post("/api/chatbot/recommend").contentType("application/json")
                        .content("""
                                {"mood":"kich_tinh","companion":"ban_be","intensity":"gay_can","ageRating":"T13"}
                                """))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(response.contains("Action movie")); assertEquals(0, stats.getPrepareStatementCount());
        assertTtl("chatbot-movies::all", 300); assertTtl("chatbot-showtimes::all", 60);
        String payload = strings.opsForValue().get("cinema:chatbot-test:v1:chatbot-movies::all");
        assertNotNull(payload); assertFalse(payload.contains("mood"));
        assertFalse(payload.contains("companion")); assertFalse(payload.contains("email"));
    }

    @Test
    void movieEditsRollbackCreationAndDeletionInvalidateOnlyAfterCommit() {
        chatbot.recommend(INPUT);
        write.executeWithoutResult(status -> {
            assertEquals(StaffService.Status.SUCCESS, staff.updateMovie(movieForm(movieId, "Uncommitted")).status());
            assertNotNull(movies.get("all")); assertNotNull(showtimes.get("all"));
            assertEquals("Uncommitted", chatbot.recommend(INPUT).movies().getFirst().title());
            status.setRollbackOnly();
        });
        var stats = stats();
        assertEquals("Action movie", chatbot.recommend(INPUT).movies().getFirst().title());
        assertEquals(0, stats.getPrepareStatementCount());
        assertEquals(StaffService.Status.SUCCESS, staff.updateMovie(movieForm(movieId, "Updated")).status());
        assertNull(movies.get("all")); assertNull(showtimes.get("all"));
        assertEquals("Updated", chatbot.recommend(INPUT).movies().getFirst().title());
        assertEquals(StaffService.Status.SUCCESS, staff.createMovie(movieForm(0, "Added")).status());
        assertNull(movies.get("all")); assertNull(showtimes.get("all"));
        int added = data.getMovies().stream().filter(movie -> movie.title().equals("Added"))
                .findFirst().orElseThrow().movieId();
        chatbot.recommend(INPUT);
        assertEquals(StaffService.Status.SUCCESS, staff.deleteMovie(added).status());
        assertNull(movies.get("all")); assertNull(showtimes.get("all"));
        assertTrue(data.getMovies().stream().noneMatch(movie -> movie.movieId() == added));
    }

    @Test
    void scheduleEditKeepsMetadataWarmAndRefreshesTimelineAfterCommit() {
        chatbot.recommend(INPUT);
        var form = scheduleForm("19:00");
        write.executeWithoutResult(status -> {
            assertEquals(StaffService.Status.SUCCESS, staff.saveSchedule(form).status());
            assertNotNull(showtimes.get("all"));
            assertEquals(format(19), chatbot.recommend(INPUT).movies().getFirst().nextShowtime());
            status.setRollbackOnly();
        });
        assertEquals(format(18), chatbot.recommend(INPUT).movies().getFirst().nextShowtime());
        assertEquals(StaffService.Status.SUCCESS, staff.saveSchedule(form).status());
        assertNotNull(movies.get("all")); assertNull(showtimes.get("all"));
        var stats = stats();
        assertEquals(format(19), chatbot.recommend(INPUT).movies().getFirst().nextShowtime());
        assertEquals(1, stats.getPrepareStatementCount(), "Only the shared scalar timeline query reloads");
    }

    @Test
    void emptyDatasetIsCachedWithoutGenreOrShowtimeQueries() {
        write.executeWithoutResult(status -> {
            for (String entity : List.of("Showtime", "MovieGenre", "Movie"))
                em.createQuery("delete from " + entity).executeUpdate();
            data.evictAllAfterCommit();
        });
        var stats = stats();
        assertTrue(chatbot.recommend(INPUT).movies().isEmpty()); assertEquals(1, stats.getPrepareStatementCount());
        stats.clear(); assertTrue(chatbot.recommend(INPUT).movies().isEmpty());
        assertEquals(0, stats.getPrepareStatementCount()); assertNull(showtimes.get("all"));
    }

    @Test
    void typedJsonSnapshotsReallyExpireWithIndependentTtls() throws Exception {
        var config = new RedisCacheConfiguration(new com.cinema.management.service.cache.CacheRefresher(transactions, Duration.ZERO));
        var shortMovies = config.chatbotMoviesStore(redis, json, true, Duration.ofSeconds(1), "cinema:chatbot-expiry:v1:");
        var shortTimes = config.chatbotShowtimesStore(redis, json, true, Duration.ofSeconds(1), "cinema:chatbot-expiry:v1:");
        var sourceMovies = new ChatbotDataCache.MetadataSnapshot(data.getMovies());
        var sourceTimes = new ChatbotDataCache.ShowtimeSnapshot(data.getShowtimes());
        shortMovies.put("all", sourceMovies); shortTimes.put("all", sourceTimes);
        assertEquals(sourceMovies, shortMovies.get("all", ChatbotDataCache.MetadataSnapshot.class));
        assertEquals(sourceTimes, shortTimes.get("all", ChatbotDataCache.ShowtimeSnapshot.class));
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while ((shortMovies.get("all") != null || shortTimes.get("all") != null) && System.nanoTime() < deadline)
            Thread.sleep(25);
        assertNull(shortMovies.get("all")); assertNull(shortTimes.get("all"));
    }

    private Movie addMovie(String title, Genre genre, Room room, boolean withShowtime) {
        Movie movie = new Movie(); movie.setTitle(title); movie.setDuration((short) 100); movie.setAgeRating("T13");
        movie.setSynopsis("Trận chiến bảo vệ công lý"); movie.setTrailer("https://youtu.be/test");
        movie.setPosterUrl("/poster.jpg"); movie.setReleaseDate(Vietnam.today()); em.persist(movie);
        MovieGenre link = new MovieGenre(); link.setMovieId(movie.getMovieId()); link.setGenreId(genre.getGenreId()); em.persist(link);
        if (withShowtime) {
            Showtime show = new Showtime(); show.setMovie(movie); show.setRoom(room); show.setDate(date);
            show.setStartTime(date.atTime(18, 0)); show.setEndTime(show.getStartTime().plusMinutes(100));
            show.setBasePrice(new BigDecimal("65000")); em.persist(show);
        }
        return movie;
    }
    private StaffMovieRequest movieForm(int id, String title) {
        var form = new StaffMovieRequest(); form.setMovieId(id); form.setTitle(title);
        form.setDuration((short) 100); form.setAgeRating("T13"); form.setGenre("Hành động");
        form.setSynopsis("Trận chiến bảo vệ công lý"); form.setReleaseDate(Vietnam.today()); return form;
    }
    private SaveScheduleRequest scheduleForm(String time) {
        var item = new SaveScheduleItemRequest(); item.setShowtimeId(showtimeId); item.setMovieId(movieId);
        item.setRoomId(roomId); item.setStartTime(time);
        var form = new SaveScheduleRequest(); form.setDate(date); form.setItems(List.of(item)); return form;
    }
    private String format(int hour) { return date.atTime(hour, 0).format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")); }
    private Statistics stats() { var stats = emf.unwrap(SessionFactory.class).getStatistics(); stats.clear(); return stats; }
    private void assertTtl(String suffix, int max) {
        Long ttl = strings.getExpire("cinema:chatbot-test:v1:" + suffix, TimeUnit.SECONDS);
        assertNotNull(ttl); assertTrue(ttl > 1800 && ttl <= max + 1800, "Kept 30 minutes longer for background refreshes");
    }
}
