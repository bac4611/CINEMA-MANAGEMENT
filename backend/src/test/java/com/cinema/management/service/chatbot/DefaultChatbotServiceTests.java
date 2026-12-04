package com.cinema.management.service.chatbot;

import com.cinema.management.model.dto.request.GenreRecommendationInput;
import com.cinema.management.model.dto.response.GenreRecommendationResult;
import com.cinema.management.service.cache.chatbot.ChatbotDataCache;
import com.cinema.management.service.cache.chatbot.ChatbotDataCache.MovieSnapshot;
import com.cinema.management.repository.theater.projection.ChatbotShowtimeData;
import com.cinema.management.service.recommendation.GenreRecommendationService;
import org.junit.jupiter.api.Test;

import java.time.*;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DefaultChatbotServiceTests {
    private final ChatbotDataCache data = mock(ChatbotDataCache.class);
    private final GenreRecommendationService genres = mock(GenreRecommendationService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-05T12:00:00Z"), ZoneOffset.UTC);
    private final DefaultChatbotService service = new DefaultChatbotService(data, genres, clock);

    @Test
    void filtersByPredictedGenreAndReturnsScoredMovies() {
        var input = new GenreRecommendationInput("kich_tinh", "ban_be", "gay_can", "T13");
        when(genres.predict(input)).thenReturn(new GenreRecommendationResult("HanhDong", "Hành động", 1));
        var action = movie(1, "Action", "Hành động", "T13", "Trận chiến bảo vệ công lý");
        var horror = movie(2, "Horror", "Kinh dị", "T18", "Bí ẩn");
        when(data.getMovies()).thenReturn(List.of(horror, action));
        when(data.getShowtimes()).thenReturn(List.of(new ChatbotShowtimeData(1, LocalDateTime.now(clock).plusDays(1))));

        var response = service.recommend(input);

        assertEquals("HanhDong", response.recommendedGenreCode());
        assertEquals(1, response.movies().size());
        assertEquals(1, response.movies().getFirst().movieId());
        assertEquals("Hành động", response.movies().getFirst().genres());
        assertNotNull(response.movies().getFirst().nextShowtime());
        assertTrue(response.movies().getFirst().score() > 5);
    }

    @Test
    void noMatchingMovieReturnsEmptyResultWithExplanation() {
        var input = new GenreRecommendationInput("so_hai", "mot_minh", "gay_can", "T18");
        when(genres.predict(input)).thenReturn(new GenreRecommendationResult("KinhDi", "Kinh dị", 1));
        when(data.getMovies()).thenReturn(List.of());

        var response = service.recommend(input);

        assertTrue(response.movies().isEmpty());
        assertTrue(response.reply().contains("chưa có phim"));
    }

    @Test
    void sameSourceDataStillProducesDifferentResultsForDifferentPreferences() {
        var child = new GenreRecommendationInput("vui", "tre_em", "gay_can", "P");
        var adult = new GenreRecommendationInput("kich_tinh", "ban_be", "gay_can", "T18");
        when(genres.predict(any())).thenReturn(new GenreRecommendationResult("HanhDong", "Hành động", 1));
        when(data.getMovies()).thenReturn(List.of(movie(1, "Family", "Hành động", "P", "Trận chiến"),
                movie(2, "Adult", "Hành động", "T18", "Trận chiến")));
        when(data.getShowtimes()).thenReturn(List.of(new ChatbotShowtimeData(1, LocalDateTime.now(clock).plusDays(1)),
                new ChatbotShowtimeData(2, LocalDateTime.now(clock).plusDays(1))));
        assertEquals(List.of(1), service.recommend(child).movies().stream().map(m -> m.movieId()).toList());
        assertEquals(2, service.recommend(adult).movies().getFirst().movieId());
    }

    @Test
    void nextShowtimeIsRecomputedFromCurrentTimeEvenWhenSourceDataIsUnchanged() {
        Clock advancing = mock(Clock.class);
        when(advancing.getZone()).thenReturn(ZoneOffset.UTC);
        when(advancing.instant()).thenReturn(clock.instant(), clock.instant().plusSeconds(7200));
        var current = new DefaultChatbotService(data, genres, advancing);
        var input = new GenreRecommendationInput("kich_tinh", "ban_be", "gay_can", "T13");
        when(genres.predict(input)).thenReturn(new GenreRecommendationResult("HanhDong", "Hành động", 1));
        when(data.getMovies()).thenReturn(List.of(movie(1, "Movie", "Hành động", "T13", "Trận chiến")));
        when(data.getShowtimes()).thenReturn(List.of(new ChatbotShowtimeData(1, LocalDateTime.now(clock).plusHours(1)),
                new ChatbotShowtimeData(1, LocalDateTime.now(clock).plusHours(3))));
        assertEquals("05/12/2026 13:00", current.recommend(input).movies().getFirst().nextShowtime());
        assertEquals("05/12/2026 15:00", current.recommend(input).movies().getFirst().nextShowtime());
    }

    @Test
    void absentPredictionSkipsSourceQueriesAndExplainsEmptyResult() {
        var input = new GenreRecommendationInput("vui", "tre_em", "nhe_nhang", "P");
        assertTrue(service.recommend(input).movies().isEmpty());
        verifyNoInteractions(data);
    }

    @Test
    void historicalShowtimeCountAndFallbackRemainCompatible() {
        var input = new GenreRecommendationInput("kich_tinh", "ban_be", "gay_can", "T13");
        when(genres.predict(input)).thenReturn(new GenreRecommendationResult("HanhDong", "Hành động", 1));
        when(data.getMovies()).thenReturn(List.of(movie(1, "Movie", "Hành động", "T13", "Trận chiến")));
        when(data.getShowtimes()).thenReturn(List.of(
                new ChatbotShowtimeData(1, LocalDateTime.now(clock).minusHours(1)),
                new ChatbotShowtimeData(1, LocalDateTime.now(clock).minusHours(2))));
        var result = service.recommend(input).movies().getFirst();
        assertEquals(2, result.showtimeCount());
        assertEquals("05/12/2026 10:00", result.nextShowtime());
    }

    private MovieSnapshot movie(int id, String title, String genreName, String rating, String synopsis) {
        return new MovieSnapshot(id, title, rating, (short) 120, synopsis, List.of(genreName));
    }
}
