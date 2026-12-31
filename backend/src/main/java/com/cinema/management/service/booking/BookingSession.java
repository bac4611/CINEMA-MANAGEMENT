package com.cinema.management.service.booking;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.util.WebUtils;

import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What a browser session remembers about a booking. Prices, rooms and times always come from the database. */
public final class BookingSession {
    public static final String HOLD_ID = "BookingHoldId";
    public static final String PAYMENT_REFERENCE = "PaymentReference";
    public static final String SHOWTIME_ID = "SelectedShowtimeId";
    private static final List<String> BOOKING_KEYS = List.of(
            HOLD_ID, "SelectedMovieId", SHOWTIME_ID, "SelectedDate", "SelectedTime",
            "SelectedFormat", "SelectedOfferCode", "SelectedSeats", "SelectedConcessions",
            PAYMENT_REFERENCE, "PaymentExpiresAtUtc");
    private static final String SELECTIONS = "PendingBookingSelections";
    private static final Duration SELECTION_LIFETIME = Duration.ofMinutes(30);
    /** One for each tab in which a visitor picked something before signing in. */
    private static final int MAXIMUM_SELECTIONS = 5;

    private BookingSession() { }

    /** What a visitor picked before signing in. The showtime is null when only a movie was picked. */
    public record PendingBookingSelection(String key, int movieId, Integer showtimeId, Instant createdAt)
            implements Serializable { }

    public static Integer userId(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        return session != null && session.getAttribute("UserID") instanceof Integer id ? id : null;
    }

    public static UUID holdId(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        Object value = session == null ? null : session.getAttribute(HOLD_ID);
        try { return value == null ? null : UUID.fromString(value.toString()); }
        catch (IllegalArgumentException exception) { return null; }
    }

    public static void clearBooking(HttpSession session) {
        if (session != null) BOOKING_KEYS.forEach(session::removeAttribute);
    }

    /** Returns the key under which this tab finds its own selection again. */
    public static String remember(HttpServletRequest request, int movieId, Integer showtimeId) {
        HttpSession session = request.getSession(true);
        synchronized (WebUtils.getSessionMutex(session)) {
            var selections = selections(session);
            var selection = new PendingBookingSelection(UUID.randomUUID().toString().substring(0, 8),
                    movieId, showtimeId, Instant.now());
            selections.add(selection);
            while (selections.size() > MAXIMUM_SELECTIONS) selections.removeFirst();
            session.setAttribute(SELECTIONS, selections);
            return selection.key();
        }
    }

    /** The selection with this key; without a key, the latest one. */
    public static Optional<PendingBookingSelection> findSelection(HttpServletRequest request, String key) {
        HttpSession session = request.getSession(false);
        if (session == null) return Optional.empty();
        var selections = selections(session);
        return key == null || key.isBlank()
                ? selections.isEmpty() ? Optional.empty() : Optional.of(selections.getLast())
                : selections.stream().filter(selection -> selection.key().equals(key)).findFirst();
    }

    /** Can be used once. Selections made in other tabs stay until they expire. */
    public static Optional<PendingBookingSelection> takeSelection(HttpServletRequest request, String key) {
        HttpSession session = request.getSession(false);
        if (session == null) return Optional.empty();
        synchronized (WebUtils.getSessionMutex(session)) {
            var found = findSelection(request, key);
            found.ifPresent(selection -> {
                var rest = selections(session);
                rest.remove(selection);
                if (rest.isEmpty()) session.removeAttribute(SELECTIONS); else session.setAttribute(SELECTIONS, rest);
            });
            return found;
        }
    }

    public static void clearSelections(HttpSession session) {
        if (session != null) session.removeAttribute(SELECTIONS);
    }

    private static List<PendingBookingSelection> selections(HttpSession session) {
        var valid = new ArrayList<PendingBookingSelection>();
        if (session.getAttribute(SELECTIONS) instanceof List<?> values) {
            Instant oldest = Instant.now().minus(SELECTION_LIFETIME);
            for (Object value : values) {
                if (value instanceof PendingBookingSelection selection && selection.createdAt().isAfter(oldest)) {
                    valid.add(selection);
                }
            }
        }
        return valid;
    }
}
