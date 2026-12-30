package com.cinema.management.repository.movie;

import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.repository.movie.projection.MovieCardData;
import com.cinema.management.repository.movie.projection.ChatbotMovieData;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface MovieRepository extends JpaRepository<Movie, Integer> {
    @Query("""
            select new com.cinema.management.repository.movie.projection.MovieCardData(
                m.movieId, m.title, m.duration, m.posterUrl, m.synopsis,
                m.releaseDate, m.ageRating, m.trailer)
            from Movie m
            """)
    List<MovieCardData> findAllCardData();

    @Query(value = """
            SELECT (SELECT COUNT(*) FROM PaymentIntents WHERE MovieID = :movieId)
                 + (SELECT COUNT(*) FROM BookingHolds WHERE MovieID = :movieId)
                 + (SELECT COUNT(*) FROM Reviews WHERE MovieID = :movieId)
            """, nativeQuery = true)
    long countBookingReferences(@Param("movieId") Integer movieId);

    @EntityGraph(attributePaths = {"country", "language"})
    @Query("select m from Movie m order by m.movieId")
    List<Movie> findAllWithCountryAndLanguage();

    List<Movie> findByTitleContainingIgnoreCaseOrderByReleaseDateDesc(String title);
    List<Movie> findByReleaseDateGreaterThanEqualOrderByReleaseDate(LocalDate releaseDate);

    // Fetch only one List collection to avoid MultipleBagFetchException.
    @EntityGraph(attributePaths = {"country", "language", "movieGenres.genre"})
    @Query("select m from Movie m where m.movieId = :movieId")
    Optional<Movie> findDetailsById(@Param("movieId") Integer movieId);

    @Query("""
            select new com.cinema.management.repository.movie.projection.ChatbotMovieData(
                m.movieId, m.title, m.ageRating, m.duration, m.synopsis)
            from Movie m order by m.movieId
            """)
    List<ChatbotMovieData> findChatbotMovieData();
}

