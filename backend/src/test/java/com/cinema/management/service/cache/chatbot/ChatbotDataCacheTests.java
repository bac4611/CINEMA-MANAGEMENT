package com.cinema.management.service.cache.chatbot;

import com.cinema.management.repository.movie.*;
import com.cinema.management.repository.movie.projection.*;
import com.cinema.management.repository.theater.ShowtimeRepository;
import com.cinema.management.repository.theater.projection.ChatbotShowtimeData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.concurrent.ConcurrentMapCache;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class ChatbotDataCacheTests {
    private final MovieRepository movies = mock(MovieRepository.class);
    private final MovieGenreRepository genres = mock(MovieGenreRepository.class);
    private final ShowtimeRepository showtimes = mock(ShowtimeRepository.class);
    private final Cache metadata = new ConcurrentMapCache("chatbot-movies");
    private final Cache schedule = new ConcurrentMapCache("chatbot-showtimes");
    private final ChatbotDataCache cache = new ChatbotDataCache(movies, genres, showtimes, metadata, schedule);

    @AfterEach
    void cleanup() {
        if (TransactionSynchronizationManager.isSynchronizationActive())
            TransactionSynchronizationManager.clearSynchronization();
        TransactionSynchronizationManager.clear();
    }

    @Test
    void batchesGenresAndCachesImmutableMetadataSeparatelyFromShowtimes() {
        when(movies.findChatbotMovieData()).thenReturn(IntStream.rangeClosed(1, 1001)
                .mapToObj(id -> new ChatbotMovieData(id, "Movie " + id, "P", (short) 100, "Synopsis")).toList());
        when(genres.findNamesByMovieIds(List.of(1001))).thenReturn(List.of(new MovieGenreName(1001, "Drama"),
                new MovieGenreName(1001, "Drama"), new MovieGenreName(1001, "")));
        var rows = cache.getMovies();
        assertEquals(List.of("Drama"), rows.getLast().genres());
        cache.getMovies();
        verify(movies).findChatbotMovieData();
        verify(genres).findNamesByMovieIds(argThat(ids -> ids.size() == 1000));
        verify(genres).findNamesByMovieIds(List.of(1001));
        verifyNoMoreInteractions(movies, genres); verifyNoInteractions(showtimes);
        assertThrows(UnsupportedOperationException.class, () -> rows.clear());
        assertThrows(UnsupportedOperationException.class, () -> rows.getLast().genres().clear());
        when(showtimes.findChatbotShowtimes()).thenReturn(List.of(new ChatbotShowtimeData(1, LocalDateTime.now())));
        assertEquals(1, cache.getShowtimes().size()); cache.getShowtimes();
        verify(showtimes).findChatbotShowtimes();
        cache.evictShowtimesAfterCommit();
        assertNotNull(metadata.get("all")); assertNull(schedule.get("all"));
    }

    @Test
    void emptyMetadataAndEmptyShowtimesAreCachedWithoutEmptyGenreQuery() {
        assertTrue(cache.getMovies().isEmpty()); cache.getMovies();
        assertTrue(cache.getShowtimes().isEmpty()); cache.getShowtimes();
        verify(movies).findChatbotMovieData(); verify(showtimes).findChatbotShowtimes();
        verifyNoInteractions(genres);
    }

    @Test
    void invalidationWaitsForCommitAndRollbackKeepsBothSnapshots() {
        cache.getMovies(); cache.getShowtimes();
        beginWrite(); cache.evictAllAfterCommit();
        assertNotNull(metadata.get("all")); assertNotNull(schedule.get("all"));
        cleanup(); // rollback
        assertNotNull(metadata.get("all"));
        beginWrite(); cache.evictAllAfterCommit();
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        assertNull(metadata.get("all")); assertNull(schedule.get("all"));
    }

    @Test
    void writeTransactionsBypassCachedValuesWithoutPublishingUncommittedMetadata() {
        cache.getMovies(); cache.getShowtimes();
        beginWrite();
        when(movies.findChatbotMovieData()).thenReturn(List.of(new ChatbotMovieData(1, "Uncommitted", "P", (short) 100, "")));
        assertEquals("Uncommitted", cache.getMovies().getFirst().title());
        cache.getShowtimes(); cleanup();
        assertTrue(cache.getMovies().isEmpty());
        verify(movies, times(2)).findChatbotMovieData();
        verify(showtimes, times(2)).findChatbotShowtimes();
    }

    @Test
    void redisFailuresFallBackAndFailedEvictionDoesNotUndoDatabaseCommit() {
        Cache broken = mock(Cache.class);
        when(broken.get(any(), any(Class.class))).thenThrow(new DataAccessResourceFailureException("offline"));
        doThrow(new DataAccessResourceFailureException("offline")).when(broken).evict("all");
        var fallback = new ChatbotDataCache(movies, genres, showtimes, broken, broken);
        assertTrue(fallback.getMovies().isEmpty()); assertTrue(fallback.getShowtimes().isEmpty());
        assertDoesNotThrow(fallback::evictAllAfterCommit);
    }

    private void beginWrite() {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        TransactionSynchronizationManager.initSynchronization();
    }
}
