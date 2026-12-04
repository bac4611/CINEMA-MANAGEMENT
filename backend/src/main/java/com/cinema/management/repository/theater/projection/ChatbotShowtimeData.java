package com.cinema.management.repository.theater.projection;

import java.time.LocalDateTime;

public record ChatbotShowtimeData(Integer movieId, LocalDateTime startTime) {
}
