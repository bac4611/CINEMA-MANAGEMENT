package com.cinema.management.service.chatbot;

import com.cinema.management.model.dto.request.GenreRecommendationInput;
import com.cinema.management.model.dto.response.ChatbotMovieResult;
import com.cinema.management.model.dto.response.ChatbotResponse;
import com.cinema.management.service.cache.chatbot.ChatbotDataCache;
import com.cinema.management.service.cache.chatbot.ChatbotDataCache.MovieSnapshot;
import com.cinema.management.service.recommendation.GenreRecommendationService;
import com.cinema.management.util.Vietnam;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

import java.text.Normalizer;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Service
public class DefaultChatbotService implements ChatbotService {
    private static final int RECOMMENDATION_LIMIT = 5;
    private static final DateTimeFormatter SHOWTIME_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");

    private final ChatbotDataCache data;
    private final GenreRecommendationService genres;
    private final Clock clock;

    @Autowired
    public DefaultChatbotService(ChatbotDataCache data, GenreRecommendationService genres) {
        this(data, genres, Clock.system(Vietnam.ZONE));
    }

    DefaultChatbotService(ChatbotDataCache data, GenreRecommendationService genres, Clock clock) {
        this.data = data;
        this.genres = genres;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public ChatbotResponse recommend(GenreRecommendationInput input) {
        var prediction = genres.predict(input);
        String genreName = prediction == null ? null : prediction.genreName();
        List<MovieSnapshot> candidates = genreName == null || genreName.isBlank() ? List.of() : data.getMovies();
        List<ChatbotMovieResult> selected = candidates.isEmpty() ? List.of()
                : recommendMovies(candidates, input, genreName, LocalDateTime.now(clock));

        return new ChatbotResponse(
                "recommend_by_mood",
                input.mood(),
                prediction == null ? null : prediction.genreCode(),
                genreName,
                composeReply(genreName, selected),
                selected);
    }

    private List<ChatbotMovieResult> recommendMovies(List<MovieSnapshot> candidates,
                                                      GenreRecommendationInput input,
                                                      String genreName, LocalDateTime now) {
        String normalizedGenre = normalizeText(genreName);
        Map<Integer, List<LocalDateTime>> times = new HashMap<>();
        data.getShowtimes().forEach(row -> times.computeIfAbsent(row.movieId(), ignored -> new ArrayList<>())
                .add(row.startTime()));
        times.values().forEach(values -> values.sort(Comparator.naturalOrder()));
        return candidates.stream()
                .filter(movie -> movie.genres().stream()
                        .anyMatch(name -> normalizeText(name).equals(normalizedGenre)))
                .map(movie -> {
                    var values = times.getOrDefault(movie.movieId(), List.of());
                    return new ScoredMovie(movie, score(movie, input, normalizedGenre, !values.isEmpty()),
                            nearestShowtime(values, now), values.size());
                })
                .filter(item -> item.score() > 0)
                .sorted(Comparator.comparingDouble(ScoredMovie::score).reversed()
                        .thenComparing(ScoredMovie::nextShowtime,
                                Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(item -> text(item.movie().title())))
                .limit(RECOMMENDATION_LIMIT)
                .map(this::toResult)
                .toList();
    }

    private double score(MovieSnapshot movie, GenreRecommendationInput input, String normalizedGenre,
                         boolean hasShowtimes) {
        double score = 5;
        String rating = text(movie.ageRating());
        String synopsis = normalizeText(movie.synopsis());

        if (rating.equalsIgnoreCase(text(input.ageRating()))) {
            score += 3;
        } else if ("P".equals(input.ageRating()) && ("T16".equals(rating) || "T18".equals(rating))) {
            score -= 5;
        }
        if ("tre_em".equals(input.companion()) || "gia_dinh".equals(input.companion())) {
            if ("P".equalsIgnoreCase(rating)) score += 3;
            if ("T18".equalsIgnoreCase(rating)) score -= 4;
        }
        if ("gay_can".equals(input.intensity())
                && containsAny(synopsis, "chien dau", "sinh ton", "rung ron", "bi an", "vu tru")) score += 2;
        if ("nhe_nhang".equals(input.intensity())
                && containsAny(synopsis, "tinh ban", "dang yeu", "gia dinh", "cau chuyen")) score += 2;

        if ("khoa hoc vien tuong".equals(normalizedGenre)
                && containsAny(synopsis, "tuong lai", "vu tru", "sieu anh hung", "chien binh")) score += 3;
        if ("hanh dong".equals(normalizedGenre)
                && containsAny(synopsis, "chien dau", "tran chien", "bao ve", "cong ly", "sinh ton")) score += 3;
        if ("hoat hinh".equals(normalizedGenre)
                && containsAny(synopsis, "doraemon", "do choi", "dang yeu", "tinh ban", "nobita")) score += 3;
        if ("tinh cam".equals(normalizedGenre)
                && containsAny(synopsis, "cau chuyen", "hoan doi", "co gai", "chang trai")) score += 3;
        if ("cam dong".equals(normalizedGenre)
                && containsAny(synopsis, "tinh ban", "dang yeu", "cau chuyen", "gia dinh")) score += 3;
        if (hasShowtimes) score += 1;
        return score;
    }

    private ChatbotMovieResult toResult(ScoredMovie item) {
        MovieSnapshot movie = item.movie();
        LocalDateTime nearest = item.nextShowtime();
        return new ChatbotMovieResult(
                movie.movieId(),
                text(movie.title()),
                String.join(", ", movie.genres()),
                text(movie.ageRating()),
                movie.duration(),
                text(movie.synopsis()),
                nearest == null ? null : nearest.format(SHOWTIME_FORMAT),
                item.showtimeCount(),
                Math.round(item.score() * 100d) / 100d);
    }

    private static LocalDateTime nearestShowtime(List<LocalDateTime> values, LocalDateTime now) {
        if (values.isEmpty()) return null;
        return values.stream().filter(value -> !value.isBefore(now)).findFirst().orElse(values.getFirst());
    }

    private static String composeReply(String genreName, List<ChatbotMovieResult> movies) {
        if (genreName == null || genreName.isBlank()) {
            return "Mình chưa dự đoán được thể loại phù hợp. Bạn thử chọn lại các tiêu chí nhé.";
        }
        if (movies.isEmpty()) {
            return "Hệ thống dự đoán thể loại " + genreName
                    + ", nhưng hiện chưa có phim thuộc thể loại này trong dữ liệu lịch chiếu.";
        }
        return "Thể loại phù hợp: " + genreName + ". Danh sách phim phù hợp nằm bên dưới.";
    }

    private static boolean containsAny(String source, String... keywords) {
        return Arrays.stream(keywords).anyMatch(source::contains);
    }

    private static String normalizeText(String value) {
        if (value == null || value.isBlank()) return "";
        String normalized = Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replace('đ', 'd');
        return Normalizer.normalize(normalized, Normalizer.Form.NFC);
    }

    private static String text(String value) {
        return value == null ? "" : value;
    }

    private record ScoredMovie(MovieSnapshot movie, double score, LocalDateTime nextShowtime, int showtimeCount) {}
}
