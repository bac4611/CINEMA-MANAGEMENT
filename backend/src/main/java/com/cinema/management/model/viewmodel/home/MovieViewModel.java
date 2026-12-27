package com.cinema.management.model.viewmodel.home;

import lombok.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import com.cinema.management.model.viewmodel.booking.ShowtimeChoiceViewModel;

@Getter @Setter @NoArgsConstructor
public class MovieViewModel {
    private int movieId;
    private String title = "";
    private short duration;
    private String posterUrl = "";
    private String synopsis = "";
    private LocalDate releaseDate;
    private String ageRating = "";
    private String trailer = "";
    private String genre = "";
    private String movieCast = "";
    private String movieDirector = "";
    private BigDecimal averageRating = BigDecimal.ZERO;
    private int reviewCount;
    private MovieReviewSummaryViewModel reviewSummary = new MovieReviewSummaryViewModel();
    private List<MovieReviewViewModel> reviews = new ArrayList<>();
    private int reviewPage = 1;
    private int reviewTotalPages = 1;
    private List<ShowtimeChoiceViewModel> showtimes = new ArrayList<>();
    private String availableFormats = "2D";
    private Integer languageId;
    private String languageName = "";
    private Integer countryId;
    private String countryName = "";

    private static final java.util.regex.Pattern TMDB_POSTER = java.util.regex.Pattern.compile(
            "https://image\\.tmdb\\.org/t/p/(?:original|w[0-9]+)/([A-Za-z0-9_.-]+)");

    public String getCardPosterUrl() {
        String url = posterUrl == null ? "" : posterUrl.trim();
        var match = TMDB_POSTER.matcher(url);
        if (match.matches()) return tmdbPoster("w342", match.group(1));
        if (url.startsWith("https://") || (url.startsWith("/") && !url.startsWith("//") && !url.contains("\\"))) {
            return url;
        }
        return "/images/posters/placeholder.svg";
    }

    public String getHeroPosterUrl() {
        var match = TMDB_POSTER.matcher(posterUrl == null ? "" : posterUrl.trim());
        return match.matches() ? tmdbPoster("w780", match.group(1)) : getCardPosterUrl();
    }

    public String getCardPosterSrcset() {
        var match = TMDB_POSTER.matcher(posterUrl == null ? "" : posterUrl.trim());
        if (!match.matches()) return null;
        String file = match.group(1);
        return tmdbPoster("w185", file) + " 185w, " + tmdbPoster("w342", file) + " 342w, "
                + tmdbPoster("w500", file) + " 500w";
    }

    public String getGenreLabel() {
        return genre == null || genre.isBlank() ? "Chưa phân loại" : genre;
    }

    private static String tmdbPoster(String size, String file) {
        return "https://image.tmdb.org/t/p/" + size + "/" + file;
    }
}

