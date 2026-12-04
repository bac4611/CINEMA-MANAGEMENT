package com.cinema.management.repository.movie.projection;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Only fields already displayed publicly; no account IDs, email or entity references. */
public record PublicReviewData(int reviewId, BigDecimal rating, String content,
                               LocalDateTime createdAt, String userFullName) {
}
