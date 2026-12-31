package com.cinema.management.controller.booking;

import com.cinema.management.model.dto.response.SeatStates;
import com.cinema.management.service.booking.BookingService;
import com.cinema.management.service.booking.BookingSession;
import com.cinema.management.service.booking.SeatStreams;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.Objects;
import java.util.UUID;

@RestController
@RequestMapping("/booking")
public class SeatStreamController {
    private final BookingService bookings;
    private final SeatStreams streams;

    public SeatStreamController(BookingService bookings, SeatStreams streams) {
        this.bookings = bookings;
        this.streams = streams;
    }

    @GetMapping(value = "/seat-events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@RequestParam int showtimeId, HttpServletRequest request, HttpServletResponse response) {
        UUID id = BookingSession.holdId(request);
        var watch = authorize(request, id, showtimeId);
        response.setHeader("Cache-Control", "private, no-store, no-transform");
        response.setHeader("X-Accel-Buffering", "no");
        return streams.open(request.getSession(false), watch.userId(), id, watch, request.getParameter("reconnect") != null);
    }

    @GetMapping("/seat-snapshot")
    public ResponseEntity<SeatStates> snapshot(@RequestParam int showtimeId, HttpServletRequest request) {
        UUID id = BookingSession.holdId(request);
        authorize(request, id, showtimeId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(SeatStates.of(bookings.getSeatHolders(showtimeId), id));
    }

    private BookingService.SeatWatch authorize(HttpServletRequest request, UUID id, int showtimeId) {
        Integer userId = BookingSession.userId(request);
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return bookings.findSeatWatch(id)
                .filter(watch -> Objects.equals(watch.userId(), userId) && watch.showtimeId() == showtimeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.GONE));
    }
}
