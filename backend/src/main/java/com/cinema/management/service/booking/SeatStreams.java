package com.cinema.management.service.booking;

import com.cinema.management.model.dto.response.SeatStates;
import com.cinema.management.repository.booking.BookingHoldRepository;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpSession;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/** One shared seat snapshot per changed screening, regardless of how many people are watching it. */
@Service
public class SeatStreams {
    private final BookingService bookings;
    private final BookingHoldRepository holds;
    private final MeterRegistry metrics;
    private final Set<Listener> listeners = ConcurrentHashMap.newKeySet();
    private final Set<Integer> changed = ConcurrentHashMap.newKeySet();
    private final Map<Integer, Instant> nextRefresh = new HashMap<>();
    private final ScheduledExecutorService dispatcher = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("seat-dispatch").factory());

    // A slow client cannot block the SQL refresh loop. Each client has at most one pending write.
    private final ThreadPoolExecutor writers = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), Thread.ofPlatform().daemon().name("seat-write-", 0).factory());

    public SeatStreams(BookingService bookings, BookingHoldRepository holds, MeterRegistry metrics) {
        this.bookings = bookings;
        this.holds = holds;
        this.metrics = metrics;
        metrics.gaugeCollectionSize("cinema.seats.connections", List.of(), listeners);
        dispatcher.scheduleWithFixedDelay(this::dispatch, 250, 250, TimeUnit.MILLISECONDS);
    }

    public synchronized SseEmitter open(HttpSession session, int userId, UUID holdId, BookingService.SeatWatch watch, boolean reconnect) {
        if (listeners.size() >= 256 || listeners.stream().filter(l -> l.userId == userId).count() >= 6
                || listeners.stream().filter(l -> l.session.getId().equals(session.getId())).count() >= 3) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        }
        SseEmitter emitter = new SseEmitter(600_000L);
        Listener listener = new Listener(session, userId, holdId, watch, emitter, new AtomicBoolean());
        emitter.onCompletion(() -> remove(listener));
        emitter.onTimeout(() -> remove(listener));
        emitter.onError(ex -> remove(listener));
        if (reconnect) metrics.counter("cinema.seats.reconnects").increment();
        listeners.add(listener);
        invalidate(watch.showtimeId());
        return emitter;
    }

    private void remove(Listener listener) {
        if (listeners.remove(listener)) metrics.counter("cinema.seats.disconnected").increment();
    }

    @TransactionalEventListener
    public void afterCommit(SeatsChanged event) {
        if (event.endedHoldId() != null) {
            listeners.stream().filter(l -> l.watch.showtimeId() == event.showtimeId()
                    && l.holdId.equals(event.endedHoldId())).forEach(this::close);
        }
        invalidate(event.showtimeId());
        metrics.counter("cinema.seats.changes").increment();
    }

    public void invalidate(int showtimeId) {
        if (listeners.stream().anyMatch(l -> l.watch.showtimeId() == showtimeId)) changed.add(showtimeId);
    }

    private void dispatch() {
        try {
            // Drain before grouping. A client joining during a refresh is included on the next pass.
            Set<Integer> pending = new HashSet<>(changed);
            pending.forEach(changed::remove);
            var groups = new HashMap<Integer, List<Listener>>();
            Instant now = Instant.now();
            for (Listener listener : listeners) {
                if (!listener.active(now)) close(listener);
                else groups.computeIfAbsent(listener.watch.showtimeId(), k -> new ArrayList<>()).add(listener);
            }
            nextRefresh.keySet().retainAll(groups.keySet());
            groups.forEach((id, group) -> {
                boolean refresh = !nextRefresh.getOrDefault(id, Instant.MIN).isAfter(now);
                if (!pending.contains(id) && !refresh) return;
                try {
                    // A cancellation on a different node can invalidate the session's hold.
                    var ids = group.stream().map(Listener::holdId).collect(Collectors.toSet());
                    var valid = holds.findWatchingIds(ids, id, now);
                    var seats = bookings.getSeatHolders(id);
                    Instant next = now.plusSeconds(15);
                    for (var seat : seats) {
                        if (!seat.sold() && seat.expiresAtUtc().isBefore(next)) next = seat.expiresAtUtc();
                    }
                    nextRefresh.put(id, next);
                    for (Listener listener : group) {
                        if (!valid.contains(listener.holdId) || !listener.active(Instant.now())) close(listener);
                        else if (listener.writing.compareAndSet(false, true)) {
                            writers.execute(() -> send(listener, SeatStates.of(seats, listener.holdId)));
                        } else {
                            // Drop a slow stream and let the client reconnect with a fresh snapshot.
                            close(listener);
                        }
                    }
                } catch (RuntimeException error) {
                    nextRefresh.put(id, now.plusSeconds(10));
                    group.forEach(this::close);
                }
            });
        } catch (RuntimeException error) {
            metrics.counter("cinema.seats.dispatch.errors").increment();
        }
    }

    private void send(Listener listener, SeatStates state) {
        try {
            if (listeners.contains(listener) && listener.active(Instant.now())) {
                listener.emitter.send(SseEmitter.event().name("seats").data(state));
            }
        } catch (IOException | IllegalStateException failure) {
            remove(listener);
        } finally {
            listener.writing.set(false);
        }
    }

    private void close(Listener listener) {
        remove(listener);
        try { listener.emitter.complete(); }
        catch (IllegalStateException ignored) { /* Client already closed. */ }
    }

    @PreDestroy
    void stop() {
        dispatcher.shutdownNow();
        writers.shutdownNow();
        listeners.forEach(this::close);
    }

    private record Listener(HttpSession session, int userId, UUID holdId, BookingService.SeatWatch watch,
                            SseEmitter emitter, AtomicBoolean writing) {
        boolean active(Instant now) {
            try {
                return watch.expiresAtUtc().isAfter(now)
                        && Objects.equals(session.getAttribute("UserID"), userId)
                        && Objects.equals(session.getAttribute(BookingSession.HOLD_ID), holdId.toString())
                        && Objects.equals(session.getAttribute(BookingSession.SHOWTIME_ID), watch.showtimeId());
            } catch (IllegalStateException invalidSession) {
                return false;
            }
        }
    }
}
