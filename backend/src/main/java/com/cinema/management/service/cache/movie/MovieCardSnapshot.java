package com.cinema.management.service.cache.movie;

import java.math.BigDecimal;
import java.time.LocalDate;

/** Immutable public card data; never contains entities, session data or view models. */
public record MovieCardSnapshot(Integer movieId, String title, short duration, String posterUrl,
                                String synopsis, LocalDate releaseDate, String ageRating, String trailer,
                                String genre, BigDecimal totalRating, long ratingCount) {
}
