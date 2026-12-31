package com.cinema.management.service.booking;

import com.cinema.management.service.cache.theater.SeatLayoutCache;
import com.cinema.management.service.cache.theater.ShowtimeCache;
import com.cinema.management.service.payment.UnmatchedPaymentService;

import com.cinema.management.model.dto.request.ConcessionRequest;
import com.cinema.management.model.dto.request.SePayWebhookRequest;
import com.cinema.management.model.dto.request.SelectShowtimeRequest;
import com.cinema.management.model.dto.response.PendingPaymentResponse;
import com.cinema.management.model.dto.response.SeatStates;
import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.*;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.payment.*;
import com.cinema.management.model.entity.theater.*;
import com.cinema.management.model.viewmodel.booking.*;
import com.cinema.management.repository.account.UserRepository;
import com.cinema.management.repository.booking.*;
import com.cinema.management.repository.booking.projection.ConcessionData;
import com.cinema.management.repository.booking.projection.HeldItemData;
import com.cinema.management.repository.booking.projection.SeatCheckData;
import com.cinema.management.repository.booking.projection.SeatHolderData;
import com.cinema.management.repository.movie.MovieCastRepository;
import com.cinema.management.repository.movie.MovieDirectorRepository;
import com.cinema.management.repository.movie.MovieRepository;
import com.cinema.management.repository.payment.*;
import com.cinema.management.repository.theater.*;
import com.cinema.management.repository.theater.projection.BookingScheduleData;
import com.cinema.management.repository.theater.projection.MovieShowtimeData;
import com.cinema.management.repository.theater.projection.SeatLayoutData;
import com.cinema.management.repository.theater.projection.ShowtimeSelectionData;
import com.cinema.management.util.Vietnam;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import io.micrometer.core.instrument.MeterRegistry;
import org.hibernate.Hibernate;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.env.Environment;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@Service
public class DefaultBookingService implements BookingService {
    private static final Duration HOLD_DURATION = Duration.ofMinutes(10);
    private static final int MAXIMUM_SEATS = 5;
    private static final String OTHER_PAYMENT_MESSAGE =
            "Bạn còn một đơn chưa thanh toán. Hãy thanh toán hoặc hủy đơn này trước khi đặt vé khác.";
    private static final int MAXIMUM_COMBO_QUANTITY = 10;
    private static final Set<String> ACTIVE_HOLD_STATUSES = Set.of("Pending", "PaymentPending", "Processing");
    private static final Pattern PAYMENT_REFERENCE = Pattern.compile(
            "(?<![A-Z0-9])COSMOS(?:\\d{20}|[A-F0-9]{26})(?![A-Z0-9])", Pattern.CASE_INSENSITIVE);

    private final UserRepository users;
    private final MovieRepository movies;
    private final MovieCastRepository movieCasts;
    private final MovieDirectorRepository movieDirectors;
    private final ShowtimeRepository showtimes;
    private final SeatRepository seats;
    private final BookingHoldRepository holds;
    private final BookingSeatHoldRepository seatHolds;
    private final BookingComboHoldRepository comboHolds;
    private final ComboRepository combos;
    private final TicketRepository tickets;
    private final BookingRepository bookings;
    private final BookingComboRepository bookingCombos;
    private final PaymentIntentRepository paymentIntents;
    private final PaymentMethodRepository paymentMethods;
    private final PaymentRepository payments;
    private final ObjectMapper json;
    private final Environment environment;
    private final SeatLayoutCache seatLayouts;
    private final ShowtimeCache scheduleCache;
    private final EntityManager entities;
    private final UnmatchedPaymentService unmatchedPayments;
    private final ApplicationEventPublisher events;
    private final MeterRegistry meters;
    private final SecureRandom random = new SecureRandom();

    public DefaultBookingService(UserRepository users, MovieRepository movies,
                                 MovieCastRepository movieCasts, MovieDirectorRepository movieDirectors,
                                 ShowtimeRepository showtimes, SeatRepository seats,
                                 BookingHoldRepository holds, BookingSeatHoldRepository seatHolds,
                                 BookingComboHoldRepository comboHolds, ComboRepository combos,
                                 TicketRepository tickets, BookingRepository bookings,
                                 BookingComboRepository bookingCombos,
                                 PaymentIntentRepository paymentIntents,
                                 PaymentMethodRepository paymentMethods, PaymentRepository payments,
                                 ObjectMapper json, Environment environment,
                                 SeatLayoutCache seatLayouts, ShowtimeCache scheduleCache,
                                 EntityManager entities, UnmatchedPaymentService unmatchedPayments,
                                 ApplicationEventPublisher events, MeterRegistry meters) {
        this.users = users;
        this.movies = movies;
        this.movieCasts = movieCasts;
        this.movieDirectors = movieDirectors;
        this.showtimes = showtimes;
        this.seats = seats;
        this.holds = holds;
        this.seatHolds = seatHolds;
        this.comboHolds = comboHolds;
        this.combos = combos;
        this.tickets = tickets;
        this.bookings = bookings;
        this.bookingCombos = bookingCombos;
        this.paymentIntents = paymentIntents;
        this.paymentMethods = paymentMethods;
        this.payments = payments;
        this.json = json;
        this.environment = environment;
        this.seatLayouts = seatLayouts;
        this.scheduleCache = scheduleCache;
        this.entities = entities;
        this.unmatchedPayments = unmatchedPayments;
        this.events = events;
        this.meters = meters;
    }

    @Override
    @Transactional(readOnly = true)
    public BookingSchedulePageViewModel getSchedule(Integer movieId, LocalDate date) {
        LocalDate today = LocalDate.now();
        LocalDate selectedDate = date == null ? today : date;
        List<BookingScheduleData> rows = scheduleRows(movieId, today);
        if (movieId != null && rows.isEmpty()) {
            return null;
        }
        // The outer join retains a filtered movie even when it has no future showtimes.
        String title = movieId == null ? null : rows.getFirst().title();
        List<BookingScheduleData> available = rows.stream().filter(row -> row.showtimeId() != null)
                .sorted(Comparator.comparing(BookingScheduleData::title)
                        .thenComparing(BookingScheduleData::date).thenComparing(BookingScheduleData::startTime))
                .toList();

        BookingSchedulePageViewModel model = new BookingSchedulePageViewModel();
        model.setToday(today);
        model.setSelectedDate(selectedDate);
        model.setMovieId(movieId);
        model.setMovieFilterTitle(title);
        model.setDateOptions(IntStream.range(0, 14)
                .mapToObj(offset -> buildDateOption(today.plusDays(offset), today, selectedDate)).toList());

        if (available.isEmpty()) {
            return model;
        }
        List<Integer> movieIds = available.stream().map(BookingScheduleData::movieId).distinct().toList();
        List<Integer> roomIds = available.stream().map(BookingScheduleData::roomId).distinct().toList();
        var details = scheduleCache.getBookingDetails(movieIds, roomIds);

        Map<Integer, List<BookingScheduleData>> byMovie = new LinkedHashMap<>();
        available.forEach(showtime -> byMovie.computeIfAbsent(showtime.movieId(), ignored -> new ArrayList<>())
                .add(showtime));
        List<BookingScheduleMovieViewModel> movieModels = new ArrayList<>();
        for (List<BookingScheduleData> values : byMovie.values()) {
            BookingScheduleData movie = values.getFirst();
            var scheduleItems = values.stream().map(this::buildScheduleShowtime).toList();
            BookingScheduleMovieViewModel item = new BookingScheduleMovieViewModel();
            item.setMovieId(movie.movieId());
            item.setTitle(movie.title());
            item.setPosterUrl(hasText(movie.posterUrl()) ? movie.posterUrl() : "/img/poster/poster1.png");
            item.setGenres(details.genres().getOrDefault(movie.movieId(), ""));
            item.setDurationMinutes(movie.duration());
            item.setAgeRating(movie.ageRating());
            item.setFormats(scheduleItems.stream().map(BookingScheduleShowtimeViewModel::getFormat)
                    .distinct().toList());
            item.setShowtimes(scheduleItems);
            movieModels.add(item);
        }
        model.setMovies(movieModels);
        return model;
    }

    @Override
    @Transactional(readOnly = true)
    public List<ShowtimeAvailability> getAvailability(Integer movieId) {
        List<BookingScheduleData> showing = scheduleRows(movieId, LocalDate.now()).stream()
                .filter(row -> row.showtimeId() != null).toList();
        if (showing.isEmpty()) return List.of();
        // Room sizes come from the cache under the same key as the page; only the seats taken are read each time.
        var details = scheduleCache.getBookingDetails(
                showing.stream().map(BookingScheduleData::movieId).distinct().toList(),
                showing.stream().map(BookingScheduleData::roomId).distinct().toList());
        // Never cached: customers must see seats taken a moment ago.
        Map<Integer, Long> taken = new HashMap<>();
        seatHolds.countTakenSeatsByShowtimeIds(showing.stream().map(BookingScheduleData::showtimeId).toList())
                .forEach(row -> taken.merge(row.id(), row.count(), Long::sum));
        return showing.stream().map(row -> availability(row.showtimeId(),
                details.roomSeats().getOrDefault(row.roomId(), 0L),
                taken.getOrDefault(row.showtimeId(), 0L))).toList();
    }

    private List<BookingScheduleData> scheduleRows(Integer movieId, LocalDate today) {
        return scheduleCache.getBookingSchedule(movieId, today, today.plusDays(13), LocalDateTime.now());
    }

    // The booking steps below use the default isolation level: each locks the hold (or all holds of the customer)
    // first and reads what it depends on afterwards. Changing the level would cost two more database round trips.
    @Override
    @Transactional
    public ShowtimePageResult prepareShowtime(int userId, int movieId, UUID currentHoldId) {
        Movie movie = movies.findDetailsById(movieId).orElse(null);
        if (movie == null) {
            return new ShowtimePageResult(Status.NOT_FOUND, null, null, null, "Không tìm thấy phim.");
        }
        BookingHold current = currentHoldId == null ? null : holds.findByIdForUpdate(currentHoldId).orElse(null);
        if (current != null && !ownedBy(current, userId)) current = null;
        if (isActive(current) && "Processing".equals(current.getStatus())) {
            return new ShowtimePageResult(Status.PROCESSING, null, null, null, "Đang xử lý thanh toán. Vui lòng đợi xác nhận.");
        }
        if (isActive(current) && "PaymentPending".equals(current.getStatus())) {
            String reference = findPendingPaymentReference(currentHoldId, userId).orElse(null);
            if (reference != null) {
                return new ShowtimePageResult(Status.PAYMENT_PENDING, null, currentHoldId, reference, null);
            }
        }
        boolean reusable = isMutable(current) && current.getMovie().getMovieId() == movieId;
        if (current != null && !reusable) {
            releaseHold(current, current.getExpiresAtUtc().isAfter(Instant.now()) ? "Cancelled" : "Expired");
            current = null;
        }
        if (current == null) {
            BookingHold paying = releaseOtherHolds(userId, other -> other.getMovie().getMovieId() == movieId);
            if (isMutable(paying)) {
                current = paying;
            } else if (paying != null) {
                if ("Processing".equals(paying.getStatus())) {
                    return new ShowtimePageResult(Status.PROCESSING, null, null, null, "Đang xử lý thanh toán. Vui lòng đợi xác nhận.");
                }
                return new ShowtimePageResult(Status.PAYMENT_PENDING, null, paying.getBookingHoldId(),
                        findPendingPaymentReference(paying.getBookingHoldId(), userId).orElseThrow(), OTHER_PAYMENT_MESSAGE);
            }
            if (current == null) current = createHold(userId, movie);
        }
        BookingViewModel model = movieView(movie);
        model.setBookingExpiresAtUtc(current.getExpiresAtUtc());
        List<ShowtimeChoiceViewModel> choices = showtimes.findUpcoming(movieId, LocalDateTime.now()).stream()
                .map(this::showtimeChoice).toList();
        model.setShowtimeChoices(choices);
        model.setAvailableFormats(choices.stream().map(ShowtimeChoiceViewModel::getFormat).distinct().sorted().toList());
        model.setAvailableDates(choices.stream().map(ShowtimeChoiceViewModel::getDate).distinct().toList());
        String today = LocalDate.now().toString();
        model.setSelectedDate(model.getAvailableDates().contains(today) ? today
                : model.getAvailableDates().stream().findFirst().orElse(""));
        model.setAvailableTimes(choices.stream().filter(item -> item.getDate().equals(model.getSelectedDate()))
                .map(ShowtimeChoiceViewModel::getTime).distinct().toList());
        model.setSelectedTime(model.getAvailableTimes().stream().findFirst().orElse(""));
        model.setCinemaFormat(model.getAvailableFormats().stream().findFirst().orElse(""));
        return new ShowtimePageResult(Status.SUCCESS, model, current.getBookingHoldId(), null, null);
    }

    @Override
    @Transactional
    public ShowtimeSelectionResult selectShowtime(int userId, UUID currentHoldId,
                                                  SelectShowtimeRequest request, boolean requireFutureShowtime) {
        if (request.getShowtimeId() <= 0) {
            return selection(Status.INVALID, currentHoldId, request, null, "Vui lòng chọn một suất chiếu trước khi chọn ghế.");
        }
        ShowtimeSelectionData showtime = showtimes.findSelectionData(request.getShowtimeId()).orElse(null);
        if (showtime == null || showtime.movieId() != request.getMovieId()
                || !showtime.startTime().isAfter(LocalDateTime.now())) {
            return selection(Status.INVALID, currentHoldId, request, null, "Suất chiếu không tồn tại hoặc đã bắt đầu.");
        }
        BookingHold hold = currentHoldId == null ? null : holds.findByIdForUpdate(currentHoldId).orElse(null);
        if (hold != null && !ownedBy(hold, userId)) hold = null;
        if (isActive(hold) && "Processing".equals(hold.getStatus())) {
            return selection(Status.PROCESSING, currentHoldId, request, null, "Đang xử lý thanh toán. Vui lòng đợi xác nhận.");
        }
        if (isActive(hold) && "PaymentPending".equals(hold.getStatus())) {
            String reference = findPendingPaymentReference(currentHoldId, userId).orElse(null);
            if (reference != null) {
                return new ShowtimeSelectionResult(Status.PAYMENT_PENDING, currentHoldId, request.getMovieId(),
                        request.getShowtimeId(), null, null, null, reference, null);
            }
        }
        boolean reusable = isMutable(hold) && hold.getMovie().getMovieId() == request.getMovieId();
        if (hold != null && !reusable) {
            releaseHold(hold, hold.getExpiresAtUtc().isAfter(Instant.now()) ? "Cancelled" : "Expired");
            hold = null;
        }
        if (hold == null) {
            BookingHold paying = releaseOtherHolds(userId, other -> other.getShowtime() != null
                    && other.getShowtime().getShowtimeId().equals(showtime.showtimeId()));
            // The same showtime chosen again after signing in, or on another device: the seats are still theirs.
            if (isMutable(paying)) return selection(Status.SUCCESS, paying.getBookingHoldId(), request, showtime, null);
            if (paying != null) {
                if ("Processing".equals(paying.getStatus())) {
                    return selection(Status.PROCESSING, currentHoldId, request, null, "Đang xử lý thanh toán. Vui lòng đợi xác nhận.");
                }
                return new ShowtimeSelectionResult(Status.PAYMENT_PENDING, paying.getBookingHoldId(), request.getMovieId(),
                        request.getShowtimeId(), null, null, null,
                        findPendingPaymentReference(paying.getBookingHoldId(), userId).orElseThrow(), OTHER_PAYMENT_MESSAGE);
            }
            hold = createHold(userId, movies.getReferenceById(showtime.movieId()),
                    showtimes.getReferenceById(showtime.showtimeId()));
        } else if (hold.getShowtime() != null && hold.getShowtime().getShowtimeId().equals(showtime.showtimeId())) {
            // Already locked and validated: retain its seats, combos and original expiry.
            return selection(Status.SUCCESS, hold.getBookingHoldId(), request, showtime, null);
        }
        if (hold.getShowtime() != null && !hold.getShowtime().getShowtimeId().equals(showtime.showtimeId())) {
            clearHeldResources(hold);
            seatsChanged(hold, true);
        }
        hold.setShowtime(showtimes.getReferenceById(showtime.showtimeId()));
        // New holds are already persisted; existing holds are managed. The transaction
        // commits and flushes before the controller receives this result.
        return selection(Status.SUCCESS, hold.getBookingHoldId(), request, showtime, null);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean isSoldOut(int userId, int showtimeId) {
        Instant now = Instant.now();
        return seatHolds.countFreeSeats(showtimeId, userId, now) == 0 && showtimes.existsById(showtimeId)
                && paymentIntents.findOpenReferencesByUserId(userId, now, Limit.of(1)).isEmpty();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<SeatWatch> findSeatWatch(UUID holdId) {
        return Optional.ofNullable(holdId).flatMap(holds::findSeatWatch)
                .filter(hold -> hold.showtimeId() != null && "Pending".equals(hold.status()) && isActive(hold.status(), hold.expiresAtUtc()))
                .map(hold -> new SeatWatch(hold.showtimeId(), hold.userId(), hold.expiresAtUtc()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<SeatHolderData> getSeatHolders(int showtimeId) {
        return seatHolds.findSeatHolders(showtimeId, Instant.now());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BookingViewModel> getSeatSelectionView(UUID holdId) {
        BookingHold hold = holdId == null ? null : holds.findSeatSelectionById(holdId).orElse(null);
        if (!isMutable(hold) || hold.getShowtime() == null) {
            return Optional.empty();
        }
        return Optional.of(buildBookingView(hold));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BookingViewModel> getBookingView(UUID holdId, boolean requireSeats) {
        return buildOrderView(holdId, requireSeats, true);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BookingViewModel> getCheckoutView(UUID holdId) {
        return buildOrderView(holdId, true, false);
    }

    private Optional<BookingViewModel> buildOrderView(UUID holdId, boolean requireSeats, boolean includeUnselectedCombos) {
        BookingHold hold = holdId == null ? null : holds.findSeatSelectionById(holdId).orElse(null);
        if (!isMutable(hold) || hold.getShowtime() == null) {
            return Optional.empty();
        }
        var selected = hold.getSeatHolds().stream()
                .sorted(Comparator.comparing(item -> item.getSeat().getSeatCode())).toList();
        if (requireSeats && (selected.isEmpty() || selected.size() > MAXIMUM_SEATS)) {
            return Optional.empty();
        }
        Showtime showtime = hold.getShowtime();
        BookingViewModel model = new BookingViewModel();
        model.setMovieId(hold.getMovie().getMovieId()); model.setMovieTitle(hold.getMovie().getTitle());
        model.setPosterUrl(hold.getMovie().getPosterUrl());
        model.setShowtimeId(showtime.getShowtimeId()); model.setSelectedDate(showtime.getDate().toString());
        model.setSelectedTime(showtime.getStartTime().format(DateTimeFormatter.ofPattern("HH:mm")));
        model.setCinemaFormat(presentationFormat(showtime)); model.setBookingExpiresAtUtc(hold.getExpiresAtUtc());
        model.setRoomName(showtime.getRoom().getRoomName()); model.setShowDate(Vietnam.date(showtime.getDate()));
        model.setOccupiedSeats(List.of());
        model.setSelectedSeats(selected.stream().map(item -> item.getSeat().getSeatCode()).toList());
        model.setSeatChoices(selected.stream().map(item -> {
            SeatChoiceViewModel choice = new SeatChoiceViewModel();
            choice.setSeatId(item.getSeatId()); choice.setSeatCode(item.getSeat().getSeatCode());
            choice.setSeatType(item.getSeat().getSeatType());
            choice.setPrice(item.getUnitPrice()); choice.setSelected(true); return choice;
        }).toList());
        model.setConcessions(combos.findConcessionData(holdId, includeUnselectedCombos).stream()
                .sorted(Comparator.comparing(ConcessionData::name))
                .map(combo -> {
                    int quantity = combo.heldQuantity() == null ? 0 : combo.heldQuantity();
                    ConcessionItemViewModel item = new ConcessionItemViewModel(); item.setId(combo.comboId());
                    item.setName(combo.name()); item.setSelectedQuantity(quantity);
                    item.setPrice(combo.heldQuantity() == null ? combo.currentPrice() : combo.heldPrice());
                    item.setStockQuantity(Math.max(0, combo.quantity() - combo.reservedQuantity() + quantity));
                    return item;
                }).toList());
        return Optional.of(model);
    }

    /**
     * Runs on every seat click, so it uses as few database round trips as possible. The default isolation level is
     * enough here: the row locks on the hold and the showtime put competing clicks and payments in line, each check
     * is read after those locks are taken, and the primary key (showtime, seat) refuses a second holder.
     */
    @Override
    @Transactional
    public SeatHoldResult updateSeat(UUID holdId, int seatId, boolean select) {
        return updateSeat(holdId, seatId, select, null, null);
    }

    @Override
    @Transactional
    public SeatHoldResult updateSeat(UUID holdId, int seatId, boolean select, Integer userId, Integer expectedShowtime) {
        BookingHold hold = mutableHoldForUpdate(holdId);
        if (hold == null || hold.getShowtime() == null) {
            return new SeatHoldResult(Status.EXPIRED, false, "Phiên giữ chỗ đã hết hạn.");
        }
        Integer showtimeId = hold.getShowtime().getShowtimeId();
        // A different tab can change the screening between the controller check and taking the row lock.
        if (userId != null && !ownedBy(hold, userId)) {
            return new SeatHoldResult(Status.UNAUTHORIZED, false, "Phiên giữ chỗ không thuộc tài khoản này.");
        }
        if (expectedShowtime != null && !expectedShowtime.equals(showtimeId)) {
            return new SeatHoldResult(Status.EXPIRED, false, "Bạn đã đổi suất chiếu ở một tab khác.");
        }
        if (!select) {
            seatHolds.deleteSeat(holdId, showtimeId, seatId);
            seatsChanged(hold, false);
            return new SeatHoldResult(Status.SUCCESS, false, null);
        }
        Showtime showtime = showtimes.findByIdForUpdate(showtimeId).orElse(null);
        // The locked showtime keeps other customers from taking its seats until this transaction ends.
        SeatCheckData seat = showtime == null ? null
                : seats.findCheckData(seatId, showtimeId, holdId).orElse(null);
        if (seat == null || !seat.roomId().equals(showtime.getRoom().getRoomId())) {
            return new SeatHoldResult(Status.INVALID, false, "Ghế không hợp lệ.");
        }
        if (holdId.equals(seat.holderId())) {
            return new SeatHoldResult(Status.SUCCESS, true, null);
        }
        if (seat.holderId() != null) {
            // Do not lock a hold that is still running: its payment locks hold then showtime, the reverse of the
            // order here, and one of the two would be cancelled as a deadlock.
            BookingHold blocking = isActive(seat.holderStatus(), seat.holderExpiresAtUtc()) ? null
                    : holds.findByIdForUpdate(seat.holderId()).orElse(null);
            if (blocking == null || isActive(blocking)) {
                return seatConflict("Ghế vừa được người khác giữ.");
            }
            releaseHold(blocking, "Expired");
        }
        if (seat.seatsInHold() >= MAXIMUM_SEATS) {
            return new SeatHoldResult(Status.INVALID, false, "Chỉ được chọn tối đa 5 ghế.");
        }
        if (seat.ticketsSold() > 0) {
            return seatConflict("Ghế đã được bán.");
        }
        BigDecimal multiplier = seat.multiplier() == null ? BigDecimal.ONE : seat.multiplier();
        BookingSeatHold newHold = new BookingSeatHold();
        newHold.setBookingHoldId(holdId);
        newHold.setShowtimeId(showtime.getShowtimeId());
        newHold.setSeatId(seatId);
        newHold.setUnitPrice(showtime.getBasePrice().multiply(multiplier));
        newHold.setHeldAtUtc(Instant.now());
        // save() would first query for a row that was just checked to be absent.
        entities.persist(newHold);
        seatsChanged(hold, false);
        return new SeatHoldResult(Status.SUCCESS, true, null);
    }

    private SeatHoldResult seatConflict(String message) {
        meters.counter("cinema.seat.conflicts").increment();
        return new SeatHoldResult(Status.CONFLICT, false, message);
    }

    /** Sent only if this transaction commits. */
    private void seatsChanged(BookingHold hold, boolean ended) {
        if (hold.getShowtime() == null) return;
        events.publishEvent(new SeatsChanged(hold.getShowtime().getShowtimeId(), ended ? hold.getBookingHoldId() : null));
    }

    @Override
    @Transactional
    public ComboHoldResult updateCombo(UUID holdId, int comboId, int change) {
        if (change == 0 || change < -MAXIMUM_COMBO_QUANTITY || change > MAXIMUM_COMBO_QUANTITY) {
            return new ComboHoldResult(Status.INVALID, 0, 0, "Thay đổi không hợp lệ.");
        }
        BookingHold hold = mutableHoldForUpdate(holdId);
        if (hold == null) {
            return new ComboHoldResult(Status.EXPIRED, 0, 0, "Phiên giữ chỗ đã hết hạn.");
        }
        Combo combo = combos.findByIdForUpdate(comboId).orElse(null);
        if (combo == null) {
            return new ComboHoldResult(Status.NOT_FOUND, 0, 0, "Không tìm thấy combo.");
        }
        BookingComboHold.Key key = new BookingComboHold.Key(holdId, comboId);
        BookingComboHold selected = comboHolds.findById(key).orElse(null);
        int quantity = selected == null ? 0 : selected.getQuantity();
        if (change > 0) {
            if (quantity + change > MAXIMUM_COMBO_QUANTITY) {
                return new ComboHoldResult(Status.INVALID, quantity,
                        availableComboStock(combo, quantity), "Mỗi combo chỉ được chọn tối đa 10.");
            }
            int stock = availableComboStock(combo, quantity);
            if (quantity + change > stock) {
                return new ComboHoldResult(Status.CONFLICT, quantity, stock,
                        stock > 0 ? "Combo chỉ còn " + stock + " phần." : "Combo đã hết hàng.");
            }
            combo.setReservedQuantity(combo.getReservedQuantity() + change);
            if (selected == null) {
                selected = new BookingComboHold();
                selected.setBookingHoldId(holdId);
                selected.setComboId(comboId);
                selected.setUnitPrice(combo.getComboPrice());
                selected.setQuantity(change);
                entities.persist(selected);
            } else {
                selected.setQuantity(quantity + change);
            }
        } else if (selected != null && quantity > 0) {
            int returned = Math.min(-change, quantity);
            if (combo.getReservedQuantity() < returned) {
                throw new IllegalStateException("ReservedQuantity của combo không hợp lệ.");
            }
            combo.setReservedQuantity(combo.getReservedQuantity() - returned);
            selected.setQuantity(quantity - returned);
            if (selected.getQuantity() == 0) {
                comboHolds.delete(selected);
            } else {
                comboHolds.save(selected);
            }
        }
        combos.save(combo);
        int updatedQuantity = Math.max(0, quantity + change);
        return new ComboHoldResult(Status.SUCCESS, updatedQuantity,
                availableComboStock(combo, updatedQuantity), null);
    }

    @Override
    @Transactional
    public ValidationResult clearCombos(UUID holdId) {
        BookingHold hold = mutableHoldForUpdate(holdId);
        if (hold == null) {
            return invalid(Status.EXPIRED, "Phiên giữ chỗ đã hết hạn.");
        }
        releaseComboReservations(holdId, false);
        return new ValidationResult(Status.SUCCESS, null);
    }

    @Override
    @Transactional
    public PaymentIntentResult startPayment(int userId, UUID holdId) {
        // Lock the hold before checking an existing payment, including PaymentPending.
        BookingHold hold = holdId == null ? null : holds.findByIdForUpdate(holdId).orElse(null);
        if (hold == null) {
            return new PaymentIntentResult(Status.EXPIRED, null, null, "Phiên giữ chỗ không hợp lệ hoặc đã hết hạn.");
        }
        if (hold.getUser() != null && hold.getUser().getUserId() != userId) {
            return new PaymentIntentResult(Status.UNAUTHORIZED, null, null, "Phiên giữ chỗ không thuộc người dùng hiện tại.");
        }
        if (!isActive(hold)) {
            if (Set.of("Pending", "PaymentPending").contains(hold.getStatus())) releaseHold(hold, "Expired");
            return new PaymentIntentResult(Status.EXPIRED, null, null, "Phiên giữ chỗ đã hết hạn.");
        }
        // The payment and the status of its hold are saved together, so only such a hold can already have one.
        if ("PaymentPending".equals(hold.getStatus())) {
            PaymentIntent existing = paymentIntents.findByBookingHoldBookingHoldIdAndStatus(holdId, "Pending").orElse(null);
            if (existing == null) {
                return new PaymentIntentResult(Status.INVALID, null, null, "Không tìm thấy phiên thanh toán đang chờ.");
            }
            if (!existing.getUser().getUserId().equals(userId)) {
                return new PaymentIntentResult(Status.UNAUTHORIZED, null, null, "Phiên thanh toán không thuộc người dùng hiện tại.");
            }
            if (!existing.getExpiresAtUtc().isAfter(Instant.now())) {
                expireIntent(existing);
                return new PaymentIntentResult(Status.EXPIRED, null, null, "Phiên thanh toán đã hết hạn.");
            }
            return new PaymentIntentResult(Status.SUCCESS, existing.getPaymentReference(), existing.getExpiresAtUtc(), null);
        }
        HeldItems items = heldItems(holdId);
        if (!isMutable(hold) || hold.getShowtime() == null || items.seats().isEmpty()
                || items.seats().size() > MAXIMUM_SEATS) {
            return new PaymentIntentResult(Status.INVALID, null, null, "Phiên giữ chỗ không hợp lệ.");
        }
        BigDecimal amount = normalizeVnd(items.seatTotal().add(items.comboTotal()));
        String reference = generatePaymentReference();
        hold.setUser(users.getReferenceById(userId));
        hold.setStatus("PaymentPending");
        PaymentIntent intent = new PaymentIntent();
        intent.setUser(hold.getUser());
        intent.setMovie(hold.getMovie());
        intent.setShowtime(hold.getShowtime());
        intent.setBookingHold(hold);
        intent.setPaymentReference(reference);
        intent.setExpectedAmount(amount);
        intent.setStatus("Pending");
        intent.setSelectedSeatCodes(items.seats().stream().map(HeldItemData::name).collect(Collectors.joining(",")));
        intent.setSelectedCombosJson(serializeCombos(items.combos()));
        intent.setCreatedAtUtc(Instant.now());
        intent.setExpiresAtUtc(hold.getExpiresAtUtc());
        paymentIntents.saveAndFlush(intent);
        seatsChanged(hold, true);
        return new PaymentIntentResult(Status.SUCCESS, reference, hold.getExpiresAtUtc(), null);
    }

    @Override
    @Transactional
    public PaymentViewResult getPaymentPage(int userId, String paymentReference) {
        var state = (unmatchedPayments.isAvailable()
                ? paymentIntents.findPaymentPageByReferenceAndUserId(paymentReference, userId)
                : paymentIntents.findPaymentPageWithoutReview(paymentReference, userId)).orElse(null);
        if (state == null) {
            return new PaymentViewResult(Status.NOT_FOUND, null, null, "Phiên thanh toán không tồn tại.");
        }
        PaymentIntent intent = state.getIntent();
        if ("Success".equals(intent.getStatus()) && intent.getBooking() != null) {
            return new PaymentViewResult(Status.SUCCESS, null, intent.getBooking().getBookingId(), null);
        }
        BookingHold hold = intent.getBookingHold();
        if (hold == null || !ownedBy(hold, userId)) {
            return new PaymentViewResult(Status.INVALID, null, null, "Dữ liệu giữ chỗ không còn hợp lệ.");
        }
        if (processing(intent, hold) || ("Pending".equals(intent.getStatus()) && state.isUnderReview())) {
            return new PaymentViewResult(Status.PROCESSING, null, null, "Đang xử lý giao dịch. Vui lòng không chuyển tiền lần nữa.");
        }
        if (!intent.getExpiresAtUtc().isAfter(Instant.now()) || !hold.getExpiresAtUtc().isAfter(Instant.now())) {
            if (expireUnlessPaid(intent)) {
                return new PaymentViewResult(Status.SUCCESS, null, intent.getBooking().getBookingId(), null);
            }
            return new PaymentViewResult(Status.EXPIRED, null, null, "Phiên thanh toán đã hết hạn.");
        }
        if (!"Pending".equals(intent.getStatus()) || !"PaymentPending".equals(hold.getStatus())) {
            return new PaymentViewResult(Status.INVALID, null, null, "Dữ liệu giữ chỗ không còn hợp lệ.");
        }
        return new PaymentViewResult(Status.SUCCESS, paymentPage(intent, hold), null, null);
    }

    private static boolean ownedBy(BookingHold hold, int userId) {
        return hold != null && hold.getUser() != null && hold.getUser().getUserId() == userId;
    }

    private static boolean processing(PaymentIntent intent, BookingHold hold) {
        return "Processing".equals(intent.getStatus()) || "Processing".equals(hold.getStatus());
    }

    private static Instant earlierExpiry(PaymentIntent intent, BookingHold hold) {
        return intent.getExpiresAtUtc().isBefore(hold.getExpiresAtUtc())
                ? intent.getExpiresAtUtc() : hold.getExpiresAtUtc();
    }

    @Override
    @Transactional(isolation = Isolation.SERIALIZABLE)
    public PaymentCompletionResult completeDevelopmentPayment(int userId, String paymentReference) {
        PaymentIntent intent = paymentIntents.findByPaymentReferenceForUpdate(paymentReference)
                .filter(value -> value.getUser().getUserId() == userId).orElse(null);
        return intent == null ? new PaymentCompletionResult(Status.NOT_FOUND, null, "Phiên thanh toán không tồn tại.")
                : completePayment(intent, "Development", null, null, "Development payment simulation", null);
    }

    @Override
    @Transactional(isolation = Isolation.SERIALIZABLE)
    public WebhookResult processSePayWebhook(SePayWebhookRequest request, String rawPayload) {
        if (request == null || request.getId() <= 0) {
            return new WebhookResult(Status.INVALID, "Invalid payload");
        }
        if (!"in".equalsIgnoreCase(request.getTransferType())) {
            return new WebhookResult(Status.SUCCESS, null);
        }
        String reference = extractPaymentReference(request.getCode(), request.getContent(), request.getDescription());
        PaymentIntent intent = reference == null ? null : paymentIntents.findByPaymentReferenceForUpdate(reference).orElse(null);
        if (request.getTransferAmount() == null) {
            return new WebhookResult(Status.INVALID, "Missing transfer amount");
        }
        if (intent == null) {
            return keepForStaff(request, null, UnmatchedPayment.Reason.NO_CODE);
        }
        if (Objects.equals(intent.getSePayTransactionId(), request.getId()) && "Success".equals(intent.getStatus())) {
            return new WebhookResult(Status.SUCCESS, null);
        }
        if (paymentIntents.existsBySePayTransactionIdAndPaymentIntentIdNot(request.getId(), intent.getPaymentIntentId())) {
            return new WebhookResult(Status.SUCCESS, null);
        }
        if ("Success".equals(intent.getStatus())) {
            return keepForStaff(request, intent, UnmatchedPayment.Reason.DUPLICATE);
        }
        if (normalizeVnd(request.getTransferAmount()).compareTo(normalizeVnd(intent.getExpectedAmount())) != 0) {
            return keepForStaff(request, intent, UnmatchedPayment.Reason.WRONG_AMOUNT);
        }
        PaymentCompletionResult result = completePayment(intent, "SePay", request.getId(),
                request.getReferenceCode(), request.getContent(), rawPayload);
        return switch (result.status()) {
            case SUCCESS -> new WebhookResult(Status.SUCCESS, null);
            case EXPIRED -> keepForStaff(request, intent, UnmatchedPayment.Reason.LATE);
            default -> keepForStaff(request, intent, UnmatchedPayment.Reason.NOT_BOOKED);
        };
    }

    /** The money has arrived, so SePay is told it was received; repeating the notification would not help. */
    private WebhookResult keepForStaff(SePayWebhookRequest request, PaymentIntent intent, UnmatchedPayment.Reason reason) {
        unmatchedPayments.record(request, intent, reason);
        return new WebhookResult(Status.SUCCESS, null);
    }

    @Override
    @Transactional
    public PaymentStatusResult getPaymentStatus(int userId, String paymentReference) {
        var state = (unmatchedPayments.isAvailable()
                ? paymentIntents.findPaymentState(paymentReference, userId)
                : paymentIntents.findPaymentStateWithoutReview(paymentReference, userId)).orElse(null);
        if (state == null) {
            return new PaymentStatusResult(Status.NOT_FOUND, null);
        }
        PaymentIntent intent = state.getIntent();
        if ("Processing".equals(intent.getStatus()) || ("Pending".equals(intent.getStatus()) && state.isUnderReview())) {
            return new PaymentStatusResult(Status.PROCESSING, null);
        }
        if ("Pending".equals(intent.getStatus()) && !intent.getExpiresAtUtc().isAfter(Instant.now())
                && !expireUnlessPaid(intent)) {
            return new PaymentStatusResult(Status.EXPIRED, null);
        }
        Status status = "Success".equals(intent.getStatus()) ? Status.SUCCESS
                : "Expired".equals(intent.getStatus()) ? Status.EXPIRED : Status.PAYMENT_PENDING;
        return new PaymentStatusResult(status, intent.getBooking() == null ? null : intent.getBooking().getBookingId());
    }

    @Override
    @Transactional(readOnly = true)
    public HoldState getHoldState(UUID holdId) {
        BookingHold hold = holdId == null ? null : holds.findById(holdId).orElse(null);
        if (hold == null) return new HoldState(Status.NOT_FOUND, null, null);
        if (!isActive(hold)) return new HoldState(Status.EXPIRED, hold.getMovie().getMovieId(),
                hold.getShowtime() == null ? null : hold.getShowtime().getShowtimeId());
        return new HoldState("PaymentPending".equals(hold.getStatus()) ? Status.PAYMENT_PENDING : Status.SUCCESS,
                hold.getMovie().getMovieId(), hold.getShowtime() == null ? null : hold.getShowtime().getShowtimeId());
    }

    @Override
    @Transactional(isolation = Isolation.SERIALIZABLE)
    public void expireHold(UUID holdId) {
        BookingHold hold = holdId == null ? null : holds.findByIdForUpdate(holdId).orElse(null);
        if (hold != null) releaseHold(hold, "Expired");
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PendingPaymentResponse> findPendingPayment(int userId) {
        return holds.findOpenOrders(userId, Instant.now(), Limit.of(1)).stream().findFirst().map(order -> {
            BookingHold hold = order.getHold();
            PaymentIntent intent = order.getIntent();
            Showtime showtime = hold.getShowtime();
            HeldItems items = heldItems(hold.getBookingHoldId());
            Instant expiry = intent == null ? hold.getExpiresAtUtc() : earlierExpiry(intent, hold);
            return new PendingPaymentResponse(intent == null ? null : intent.getPaymentReference(),
                    intent == null ? hold.getBookingHoldId() : null,
                    hold.getMovie().getTitle(), hold.getMovie().getPosterUrl(), showtime.getDate().toString(),
                    showtime.getStartTime().format(DateTimeFormatter.ofPattern("HH:mm")),
                    showtime.getRoom().getRoomName(), presentationFormat(showtime),
                    items.seats().stream().map(HeldItemData::name).toList(),
                    items.combos().stream().map(item -> new PendingPaymentResponse.Item(item.name(), item.quantity())).toList(),
                    intent == null ? normalizeVnd(items.seatTotal().add(items.comboTotal())) : intent.getExpectedAmount(),
                    Math.max(0, Duration.between(Instant.now(), expiry).toMillis()),
                    intent != null && (processing(intent, hold) || unmatchedPayments.isUnderReview(intent.getPaymentIntentId())));
        });
    }

    @Override
    @Transactional(readOnly = true)
    public ShowtimeSelectionResult resumeHold(int userId, UUID holdId) {
        BookingHold hold = holdId == null ? null : holds.findDetailsById(holdId).orElse(null);
        if (!ownedBy(hold, userId) || !isActive(hold) || hold.getShowtime() == null) {
            return new ShowtimeSelectionResult(Status.EXPIRED, null, 0, 0, null, null, null, null,
                    "Đơn này đã hết hạn hoặc đã hủy, ghế và combo đã được hoàn lại.");
        }
        Showtime showtime = hold.getShowtime();
        String reference = isMutable(hold) ? null : findPendingPaymentReference(holdId, userId).orElse(null);
        return new ShowtimeSelectionResult(isMutable(hold) ? Status.SUCCESS
                : reference == null ? Status.PROCESSING : Status.PAYMENT_PENDING,
                holdId, hold.getMovie().getMovieId(), showtime.getShowtimeId(), presentationFormat(showtime),
                showtime.getDate().toString(), showtime.getStartTime().format(DateTimeFormatter.ofPattern("HH:mm")), reference,
                isMutable(hold) || reference != null ? null : "Đang xử lý thanh toán. Vui lòng đợi xác nhận.");
    }

    /** What a hold costs is always added up from the prices saved when its seats and combos were chosen. */
    private record HeldItems(List<HeldItemData> seats, List<HeldItemData> combos) {
        BigDecimal seatTotal() { return seats.stream().map(HeldItemData::price).reduce(BigDecimal.ZERO, BigDecimal::add); }
        BigDecimal comboTotal() { return combos.stream().map(HeldItemData::price).reduce(BigDecimal.ZERO, BigDecimal::add); }
    }

    private HeldItems heldItems(UUID holdId) {
        List<HeldItemData> items = seatHolds.findHeldItems(holdId);
        return new HeldItems(items.stream().filter(HeldItemData::seat).sorted(Comparator.comparing(HeldItemData::name)).toList(),
                items.stream().filter(item -> !item.seat()).toList());
    }

    /**
     * Locks the payment first, like the bank's notification does: whichever comes second waits and then sees what the
     * other one did. The default isolation level keeps the earlier, unlocked reads from blocking that notification.
     */
    @Override
    @Transactional
    public ResumeResult resumePayment(int userId, String paymentReference) {
        ResumeResult result = resume(userId, paymentReference);
        meters.counter("cinema.payment.resumed", "result", result.bookingId() != null ? "paid"
                : result.status() == Status.SUCCESS ? "resumed" : result.status() == Status.EXPIRED ? "expired" : "refused")
                .increment();
        return result;
    }

    private ResumeResult resume(int userId, String paymentReference) {
        String reference = hasText(paymentReference) ? paymentReference
                : paymentIntents.findOpenReferencesByUserId(userId, Instant.now(), Limit.of(1)).stream()
                        .findFirst().orElse(null);
        PaymentIntent intent = lockOwnPayment(userId, reference);
        if (intent == null) {
            return new ResumeResult(Status.NOT_FOUND, null, null, null, "Không tìm thấy đơn chờ thanh toán.");
        }
        if ("Success".equals(intent.getStatus()) && intent.getBooking() != null) {
            return new ResumeResult(Status.SUCCESS, null, reference, intent.getBooking().getBookingId(), null);
        }
        BookingHold hold = lockPaymentHold(intent, userId);
        if (hold == null) return new ResumeResult(Status.NOT_FOUND, null, null, null, "Không tìm thấy đơn chờ thanh toán.");
        if (processing(intent, hold) || unmatchedPayments.isUnderReview(intent.getPaymentIntentId())) {
            return new ResumeResult(Status.PROCESSING, null, null, null, "Rạp đang kiểm tra giao dịch. Vui lòng không chuyển khoản lần nữa.");
        }
        if (!"Pending".equals(intent.getStatus()) || !earlierExpiry(intent, hold).isAfter(Instant.now())) {
            expireIntent(intent);
            return new ResumeResult(Status.EXPIRED, null, null, null,
                    "Đơn này đã hết hạn hoặc đã hủy, ghế và combo đã được hoàn lại.");
        }
        if (!"PaymentPending".equals(hold.getStatus())) {
            return new ResumeResult(Status.INVALID, null, null, null, "Dữ liệu giữ chỗ không còn hợp lệ.");
        }
        return new ResumeResult(Status.SUCCESS, hold.getBookingHoldId(), reference, null, null);
    }

    @Override
    @Transactional
    public CancelResult cancelPayment(int userId, String paymentReference) {
        PaymentIntent intent = lockOwnPayment(userId, paymentReference);
        if (intent == null) return new CancelResult(Status.NOT_FOUND, null, "Không tìm thấy đơn chờ thanh toán.");
        if ("Success".equals(intent.getStatus()) && intent.getBooking() != null) {
            return new CancelResult(Status.CONFLICT, intent.getBooking().getBookingId(),
                    "Đơn đã được thanh toán nên không thể hủy.");
        }
        BookingHold hold = lockPaymentHold(intent, userId);
        if (hold == null) return new CancelResult(Status.NOT_FOUND, null, "Không tìm thấy đơn chờ thanh toán.");
        if (processing(intent, hold)) return new CancelResult(Status.CONFLICT, null, "Đơn đang xử lý thanh toán nên chưa thể hủy.");
        if (!"Pending".equals(intent.getStatus()) || !"PaymentPending".equals(hold.getStatus())
                || !earlierExpiry(intent, hold).isAfter(Instant.now())) {
            expireIntent(intent);
            return new CancelResult(Status.EXPIRED, null, "Đơn này đã hết hạn hoặc đã hủy.");
        }
        if (unmatchedPayments.isUnderReview(intent.getPaymentIntentId())) {
            return new CancelResult(Status.CONFLICT, null,
                    "Rạp đã nhận được một khoản chuyển cho đơn này và đang kiểm tra, nên chưa thể hủy đơn.");
        }
        releaseHold(hold, "Cancelled");
        return new CancelResult(Status.SUCCESS, null, null);
    }

    @Override
    @Transactional
    public CancelResult cancelBooking(Integer userId, UUID holdId) {
        if (holdId == null) return new CancelResult(Status.NOT_FOUND, null, null);
        String reference = paymentIntents.findReferencesByHoldId(holdId, Limit.of(1)).stream().findFirst().orElse(null);
        if (reference != null && userId != null) return cancelPayment(userId, reference);
        BookingHold hold = holds.findByIdForUpdate(holdId).orElse(null);
        if (userId == null || !ownedBy(hold, userId)) {
            return new CancelResult(Status.NOT_FOUND, null, null);
        }
        if (!"Pending".equals(hold.getStatus())) {
            return new CancelResult(Status.CONFLICT, null, "Trạng thái đơn vừa thay đổi. Vui lòng kiểm tra lại.");
        }
        releaseHold(hold, "Cancelled");
        return new CancelResult(Status.SUCCESS, null, null);
    }

    private BookingHold lockPaymentHold(PaymentIntent intent, int userId) {
        if (intent.getBookingHold() == null) return null;
        return holds.findByIdForUpdate(intent.getBookingHold().getBookingHoldId())
                .filter(hold -> ownedBy(hold, userId)).orElse(null);
    }

    private PaymentIntent lockOwnPayment(int userId, String paymentReference) {
        return !hasText(paymentReference) ? null : paymentIntents.findByPaymentReferenceForUpdate(paymentReference)
                .filter(intent -> intent.getUser().getUserId() == userId).orElse(null);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Booking> getCompletedBooking(int userId, int bookingId) {
        Optional<Booking> result = bookings.findWithTicketsByIdAndUserId(bookingId, userId);
        // The same managed Booking is returned each time; these fill in its other lists.
        result.ifPresent(booking -> {
            bookings.findWithCombosById(bookingId);
            bookings.findWithPaymentsById(bookingId);
        });
        return result;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<String> findPendingPaymentReference(UUID holdId, Integer userId) {
        return paymentIntents.findByBookingHoldBookingHoldIdAndStatus(holdId, "Pending")
                .filter(intent -> userId == null || intent.getUser().getUserId().equals(userId))
                .map(PaymentIntent::getPaymentReference);
    }

    /** The caller must have loaded the intent with findByPaymentReferenceForUpdate in this transaction. */
    private PaymentCompletionResult completePayment(PaymentIntent intent, String methodName, Long transactionId,
                                                    String referenceCode, String content, String rawPayload) {
        if ("Success".equals(intent.getStatus()) && intent.getBooking() != null)
            return completion(Status.SUCCESS, intent.getBooking().getBookingId(), null);
        if (intent.getBookingHold() == null) return completion(Status.INVALID, null, "Phiên thanh toán chưa liên kết giữ chỗ.");
        BookingHold hold = holds.findByIdForUpdate(intent.getBookingHold().getBookingHoldId()).orElse(null);
        if (hold == null) return completion(Status.INVALID, null, "Không tìm thấy dữ liệu giữ chỗ.");
        if (!intent.getExpiresAtUtc().isAfter(Instant.now())) {
            expireIntent(intent);
            return completion(Status.EXPIRED, null, "Phiên thanh toán đã hết hạn.");
        }
        if (!"PaymentPending".equals(hold.getStatus()))
            return completion(Status.CONFLICT, null, "Giữ chỗ không còn ở trạng thái thanh toán.");
        if (hold.getSeatHolds().isEmpty() || hold.getSeatHolds().size() > MAXIMUM_SEATS)
            return failedCompletion(hold, Status.INVALID, "Số lượng ghế không hợp lệ.");
        BigDecimal total = normalizeVnd(hold.getSeatHolds().stream().map(BookingSeatHold::getUnitPrice)
                .reduce(BigDecimal.ZERO, BigDecimal::add).add(hold.getComboHolds().stream()
                        .map(item -> item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity())))
                        .reduce(BigDecimal.ZERO, BigDecimal::add)));
        if (total.compareTo(normalizeVnd(intent.getExpectedAmount())) != 0)
            return failedCompletion(hold, Status.CONFLICT, "Số tiền không khớp với dữ liệu giữ chỗ.");
        Showtime showtime = showtimes.findByIdForUpdate(hold.getShowtime().getShowtimeId()).orElseThrow();
        if (tickets.existsByShowtimeShowtimeIdAndSeatSeatIdIn(showtime.getShowtimeId(),
                hold.getSeatHolds().stream().map(BookingSeatHold::getSeatId).toList()))
            return failedCompletion(hold, Status.CONFLICT, "Một hoặc nhiều ghế đã được bán.");
        for (BookingComboHold item : hold.getComboHolds()) {
            Combo combo = combos.findByIdForUpdate(item.getComboId()).orElse(null);
            if (combo == null || combo.getQuantity() < item.getQuantity()
                    || combo.getReservedQuantity() < item.getQuantity())
                return failedCompletion(hold, Status.CONFLICT, "Tồn kho combo không còn hợp lệ.");
            combo.setQuantity(combo.getQuantity() - item.getQuantity());
            combo.setReservedQuantity(combo.getReservedQuantity() - item.getQuantity());
            combos.save(combo);
        }
        PaymentMethod method = paymentMethods.findByMethodNameIgnoreCase(methodName).orElseGet(() -> {
            PaymentMethod value = new PaymentMethod(); value.setMethodName(methodName); return paymentMethods.save(value);
        });
        Booking booking = new Booking();
        booking.setUser(intent.getUser());
        booking.setBookingDate(LocalDateTime.now());
        booking.setTotalAmount(total);
        booking.setStatus("Confirmed");
        bookings.save(booking);
        for (BookingSeatHold item : hold.getSeatHolds()) {
            Ticket ticket = new Ticket();
            ticket.setBooking(booking); ticket.setShowtime(showtime); ticket.setSeat(item.getSeat());
            ticket.setTicketCode("TKT-" + UUID.randomUUID().toString().replace("-", ""));
            tickets.save(ticket);
        }
        for (BookingComboHold item : hold.getComboHolds()) {
            BookingCombo value = new BookingCombo();
            value.setBookingId(booking.getBookingId()); value.setComboId(item.getComboId());
            value.setQuantity(item.getQuantity()); value.setUnitPrice(item.getUnitPrice());
            entities.persist(value);
        }
        Payment payment = new Payment();
        payment.setBooking(booking); payment.setPaymentMethod(method); payment.setAmount(total);
        payment.setPaymentDate(LocalDateTime.now()); payment.setStatus("Success"); payments.save(payment);
        intent.setBooking(booking); intent.setStatus("Success"); intent.setSePayTransactionId(transactionId);
        intent.setSePayReferenceCode(referenceCode); intent.setSePayContent(content);
        intent.setWebhookPayload(rawPayload); intent.setPaidAtUtc(Instant.now());
        paymentIntents.save(intent);
        // Set before the deletes, which flush pending changes, so that the hold is updated only once.
        hold.setStatus("Completed"); holds.save(hold);
        seatHolds.deleteByBookingHoldId(hold.getBookingHoldId());
        comboHolds.deleteByBookingHoldId(hold.getBookingHoldId());
        seatsChanged(hold, true);
        events.publishEvent(new BookingPaid(booking.getUser().getUserId(), booking.getBookingId()));
        return completion(Status.SUCCESS, booking.getBookingId(), null);
    }

    private PaymentCompletionResult failedCompletion(BookingHold hold, Status status, String message) {
        hold.setStatus("PaymentPending");
        holds.save(hold);
        return completion(status, null, message);
    }

    private BookingViewModel buildBookingView(BookingHold hold) {
        Showtime showtime = hold.getShowtime();
        List<SeatLayoutData> layout = seatLayouts.getLayout(showtime.getRoom().getRoomId());
        List<SeatLayoutData> roomSeats = layout.stream().filter(row -> row.seatId() != null)
                .sorted(Comparator.comparing(SeatLayoutData::seatCode)).toList();
        SeatStates states = SeatStates.of(seatHolds.findSeatHolders(showtime.getShowtimeId(), Instant.now()),
                hold.getBookingHoldId());
        Set<Integer> held = new HashSet<>(states.held());
        Set<Integer> occupied = new HashSet<>(states.sold());
        occupied.addAll(held);
        Map<String, BigDecimal> multipliers = new HashMap<>();
        layout.stream().filter(row -> row.seatId() == null)
                .forEach(row -> multipliers.put(row.seatType(), row.multiplier()));
        Map<Integer, BookingSeatHold> ownSeats = new HashMap<>();
        hold.getSeatHolds().forEach(item -> ownSeats.put(item.getSeatId(), item));
        BookingViewModel model = new BookingViewModel();
        model.setMovieId(hold.getMovie().getMovieId()); model.setMovieTitle(hold.getMovie().getTitle());
        model.setPosterUrl(hold.getMovie().getPosterUrl());
        model.setShowtimeId(showtime.getShowtimeId()); model.setSelectedDate(showtime.getDate().toString());
        model.setSelectedTime(showtime.getStartTime().format(DateTimeFormatter.ofPattern("HH:mm")));
        model.setCinemaFormat(presentationFormat(showtime)); model.setBookingExpiresAtUtc(hold.getExpiresAtUtc());
        model.setSelectedSeats(hold.getSeatHolds().stream().map(item -> item.getSeat().getSeatCode()).sorted().toList());
        model.setOccupiedSeats(roomSeats.stream().filter(item -> occupied.contains(item.seatId()))
                .map(SeatLayoutData::seatCode).toList());
        model.setStandardTicketPrice(showtime.getBasePrice().multiply(multipliers.getOrDefault("Regular", BigDecimal.ONE)));
        model.setVipTicketPrice(showtime.getBasePrice().multiply(multipliers.getOrDefault("VIP", BigDecimal.ONE)));
        model.setSweetboxTicketPrice(showtime.getBasePrice().multiply(multipliers.getOrDefault("Couple", BigDecimal.ONE)));
        model.setSeatChoices(roomSeats.stream().map(seat -> {
            SeatChoiceViewModel choice = new SeatChoiceViewModel(); choice.setSeatId(seat.seatId());
            choice.setSeatCode(seat.seatCode()); choice.setSeatType(seat.seatType());
            choice.setOccupied(occupied.contains(seat.seatId())); choice.setHeldByOther(held.contains(seat.seatId())); choice.setSelected(ownSeats.containsKey(seat.seatId()));
            choice.setPrice(ownSeats.containsKey(seat.seatId()) ? ownSeats.get(seat.seatId()).getUnitPrice()
                    : showtime.getBasePrice().multiply(multipliers.getOrDefault(seat.seatType(), BigDecimal.ONE)));
            return choice;
        }).toList());
        return model;
    }

    private PaymentPageViewModel paymentPage(PaymentIntent intent, BookingHold hold) {
        HeldItems items = heldItems(hold.getBookingHoldId());
        PaymentPageViewModel model = new PaymentPageViewModel();
        model.setPaymentReference(intent.getPaymentReference()); model.setMovieTitle(hold.getMovie().getTitle());
        model.setPosterUrl(hold.getMovie().getPosterUrl());
        model.setSelectedDate(hold.getShowtime().getDate().toString());
        model.setSelectedTime(hold.getShowtime().getStartTime().format(DateTimeFormatter.ofPattern("HH:mm")));
        model.setCinemaFormat(presentationFormat(hold.getShowtime()));
        model.setRoomName(hold.getShowtime().getRoom().getRoomName());
        model.setShowDate(Vietnam.date(hold.getShowtime().getDate()));
        model.setCustomerEmail(intent.getUser().getEmail());
        model.setSelectedSeats(items.seats().stream().map(HeldItemData::name).toList());
        model.setConcessions(items.combos().stream().map(value -> {
            ConcessionItemViewModel item = new ConcessionItemViewModel(); item.setId(value.id());
            item.setName(value.name() == null ? "Combo " + value.id() : value.name());
            item.setPrice(value.unitPrice()); item.setSelectedQuantity(value.quantity()); return item;
        }).toList());
        model.setTicketSubtotal(items.seatTotal());
        model.setConcessionSubtotal(items.comboTotal());
        model.setTotalAmount(intent.getExpectedAmount()); model.setQrImageUrl(qrUrl(intent));
        model.setExpiresAtUtc(earlierExpiry(intent, hold));
        model.setShowDevelopmentPaymentButton(Arrays.stream(environment.getActiveProfiles())
                .anyMatch(profile -> profile.equalsIgnoreCase("dev") || profile.equalsIgnoreCase("development")));
        return model;
    }

    /**
     * For pages that read a payment without locking it: the bank may be confirming it at this moment, so its state is
     * read again under the lock before it is closed. Returns true when it turns out to have been paid.
     */
    private boolean expireUnlessPaid(PaymentIntent intent) {
        entities.refresh(intent, LockModeType.PESSIMISTIC_WRITE);
        if ("Success".equals(intent.getStatus()) && intent.getBooking() != null) return true;
        BookingHold hold = intent.getBookingHold();
        if (hold != null && Hibernate.isInitialized(hold)) entities.refresh(hold, LockModeType.PESSIMISTIC_WRITE);
        expireIntent(intent);
        return false;
    }

    private void expireIntent(PaymentIntent intent) {
        if (!"Pending".equals(intent.getStatus())) return;
        intent.setStatus("Expired"); intent.setExpiresAtUtc(Instant.now()); paymentIntents.save(intent);
        if (intent.getBookingHold() != null) {
            BookingHold hold = holds.findByIdForUpdate(intent.getBookingHold().getBookingHoldId()).orElse(null);
            if (hold != null) releaseHold(hold, "Expired");
        }
    }

    private void releaseHold(BookingHold hold, String status) {
        if (!Set.of("Cancelled", "Expired").contains(status)) throw new IllegalArgumentException("Invalid final status");
        if (!Set.of("Pending", "PaymentPending", "Processing").contains(hold.getStatus())) return;
        hold.setStatus("Releasing"); holds.saveAndFlush(hold);
        releaseComboReservations(hold.getBookingHoldId(), true);
        seatHolds.deleteByBookingHoldId(hold.getBookingHoldId());
        paymentIntents.findByBookingHoldBookingHoldIdAndStatus(hold.getBookingHoldId(), "Pending").ifPresent(intent -> {
            intent.setStatus("Expired"); intent.setExpiresAtUtc(Instant.now()); paymentIntents.save(intent);
        });
        hold.setStatus(status); holds.save(hold);
        seatsChanged(hold, true);
    }

    private void clearHeldResources(BookingHold hold) {
        releaseComboReservations(hold.getBookingHoldId(), true);
        seatHolds.deleteByBookingHoldId(hold.getBookingHoldId());
    }

    private void releaseComboReservations(UUID holdId, boolean delete) {
        for (BookingComboHold item : comboHolds.findByBookingHoldId(holdId)) {
            Combo combo = combos.findByIdForUpdate(item.getComboId()).orElseThrow();
            if (combo.getReservedQuantity() < item.getQuantity())
                throw new IllegalStateException("ReservedQuantity của combo không hợp lệ.");
            combo.setReservedQuantity(combo.getReservedQuantity() - item.getQuantity()); combos.save(combo);
        }
        if (delete) comboHolds.deleteByBookingHoldId(holdId);
        else comboHolds.deleteByBookingHoldId(holdId);
    }

    /**
     * A customer holds seats for one booking at a time, however many browsers they use. Gives back what their other
     * holds have, except one that is being paid: money may already be on its way, so that hold is returned instead.
     * Otherwise returns the hold to go on with, if there is one.
     */
    private BookingHold releaseOtherHolds(int userId, Predicate<BookingHold> usable) {
        List<BookingHold> others = holds.findActiveByUserIdForUpdate(userId, Instant.now());
        for (BookingHold other : others) {
            if ("PaymentPending".equals(other.getStatus()) || "Processing".equals(other.getStatus())) return other;
        }
        BookingHold kept = others.stream().filter(usable).findFirst().orElse(null);
        others.stream().filter(other -> other != kept).forEach(other -> releaseHold(other, "Cancelled"));
        return kept;
    }

    private BookingHold createHold(int userId, Movie movie) {
        return createHold(userId, movie, null);
    }

    private BookingHold createHold(int userId, Movie movie, Showtime showtime) {
        BookingHold hold = new BookingHold(); hold.setBookingHoldId(UUID.randomUUID()); hold.setMovie(movie);
        // Populate the selected showtime before INSERT: generated ROWVERSION can
        // force insertion on persist, so setting it afterwards causes an extra UPDATE.
        hold.setShowtime(showtime);
        hold.setUser(users.getReferenceById(userId)); hold.setStatus("Pending"); hold.setCreatedAtUtc(Instant.now());
        hold.setExpiresAtUtc(Instant.now().plus(HOLD_DURATION)); return holds.save(hold);
    }

    private BookingHold mutableHoldForUpdate(UUID holdId) {
        BookingHold hold = holdId == null ? null : holds.findByIdForUpdate(holdId).orElse(null);
        if (hold != null && !isActive(hold) && Set.of("Pending", "PaymentPending").contains(hold.getStatus())) {
            releaseHold(hold, "Expired"); return null;
        }
        return isMutable(hold) ? hold : null;
    }

    private boolean isActive(BookingHold hold) {
        return hold != null && isActive(hold.getStatus(), hold.getExpiresAtUtc());
    }

    private boolean isActive(String status, Instant expiresAtUtc) {
        return expiresAtUtc != null && expiresAtUtc.isAfter(Instant.now()) && ACTIVE_HOLD_STATUSES.contains(status);
    }

    private boolean isMutable(BookingHold hold) { return isActive(hold) && "Pending".equals(hold.getStatus()); }

    private ShowtimeAvailability availability(int showtimeId, long totalSeats, long taken) {
        int remaining = Math.toIntExact(Math.max(0L, totalSeats - taken));
        boolean low = remaining > 0 && (remaining <= 20 || remaining <= totalSeats * .15);
        return new ShowtimeAvailability(showtimeId, remaining,
                remaining == 0 ? "Hết vé" : low ? "Còn ít ghế" : remaining + " ghế trống", low, remaining == 0);
    }

    private BookingScheduleShowtimeViewModel buildScheduleShowtime(BookingScheduleData showtime) {
        BookingScheduleShowtimeViewModel item = new BookingScheduleShowtimeViewModel();
        item.setShowtimeId(showtime.showtimeId()); item.setMovieId(showtime.movieId());
        item.setDate(showtime.date().toString()); item.setDateLabel(showtime.date().format(DateTimeFormatter.ofPattern("dd/MM/yyyy")));
        item.setTime(showtime.startTime().format(DateTimeFormatter.ofPattern("HH:mm"))); item.setFormat(resolveFormat(showtime));
        item.setRoomName(showtime.roomName());
        item.setLate(showtime.startTime().toLocalTime().compareTo(LocalTime.of(22, 0)) >= 0);
        return item;
    }

    private BookingScheduleDateOption buildDateOption(LocalDate date, LocalDate today, LocalDate selected) {
        BookingScheduleDateOption item = new BookingScheduleDateOption(); item.setDate(date); item.setValue(date.toString());
        item.setDateLabel(date.format(DateTimeFormatter.ofPattern("dd/MM")));
        item.setWeekdayLabel(switch (date.getDayOfWeek()) { case MONDAY -> "T2"; case TUESDAY -> "T3";
            case WEDNESDAY -> "T4"; case THURSDAY -> "T5"; case FRIDAY -> "T6"; case SATURDAY -> "T7"; default -> "CN"; });
        item.setToday(date.equals(today)); item.setSelected(date.equals(selected)); return item;
    }

    private BookingViewModel movieView(Movie movie) {
        BookingViewModel model = new BookingViewModel(); model.setMovieId(movie.getMovieId()); model.setMovieTitle(movie.getTitle());
        model.setSynopsis(movie.getSynopsis()); model.setAgeRating(movie.getAgeRating()); model.setDurationMinutes(movie.getDuration());
        model.setPosterUrl(movie.getPosterUrl()); model.setGenre(movie.getMovieGenres().stream().map(value -> value.getGenre().getName())
                .reduce((a,b) -> a + ", " + b).orElse(""));
        model.setLanguage(movie.getLanguage() == null ? "" : movie.getLanguage().getLanguageName());
        model.setCountry(movie.getCountry() == null ? "" : movie.getCountry().getCountryName());
        model.setDirector(String.join(", ", movieDirectors.findPersonNamesByMovieId(movie.getMovieId())));
        model.setCast(String.join(", ", movieCasts.findPersonNamesByMovieId(movie.getMovieId())));
        return model;
    }

    private ShowtimeChoiceViewModel showtimeChoice(MovieShowtimeData showtime) {
        ShowtimeChoiceViewModel item = new ShowtimeChoiceViewModel(); item.setShowtimeId(showtime.showtimeId());
        item.setDate(showtime.date().toString()); item.setTime(showtime.startTime().format(DateTimeFormatter.ofPattern("HH:mm")));
        item.setFormat(presentationFormat(showtime.roomName())); item.setRoomName(showtime.roomName()); return item;
    }

    private ShowtimeSelectionResult selection(Status status, UUID holdId, SelectShowtimeRequest request,
                                               ShowtimeSelectionData showtime, String message) {
        String format = showtime == null ? null
                : (showtime.roomName().toUpperCase(Locale.ROOT).contains("IMAX") ? "IMAX" : "2D");
        return new ShowtimeSelectionResult(status, holdId, request.getMovieId(), request.getShowtimeId(),
                format,
                showtime == null ? null : showtime.date().toString(),
                showtime == null ? null : showtime.startTime().format(DateTimeFormatter.ofPattern("HH:mm")), null, message);
    }

    private String resolveFormat(BookingScheduleData showtime) {
        String voice = showtime.languageName() != null
                && showtime.languageName().toLowerCase(Locale.ROOT).contains("vi")
                ? "LỒNG TIẾNG" : "PHỤ ĐỀ";
        return (showtime.roomName().toUpperCase(Locale.ROOT).contains("IMAX") ? "IMAX 2D" : "2D") + " " + voice;
    }

    private String presentationFormat(Showtime showtime) {
        return presentationFormat(showtime.getRoom().getRoomName());
    }

    private String presentationFormat(String roomName) {
        return Room.formatOf(roomName);
    }

    private String serializeCombos(List<HeldItemData> values) {
        try {
            return json.writeValueAsString(values.stream().map(value -> {
                ConcessionRequest item = new ConcessionRequest(); item.setComboId(value.id());
                item.setQuantity(value.quantity()); return item;
            }).toList());
        } catch (JacksonException exception) { throw new IllegalStateException("Cannot serialize combos", exception); }
    }

    /** The second and eight random digits, so that looking for an equal one first is not worth a database round trip. */
    private String generatePaymentReference() {
        return "COSMOS" + DateTimeFormatter.ofPattern("yyMMddHHmmss").withZone(ZoneOffset.UTC).format(Instant.now())
                + "%08d".formatted(random.nextInt(100_000_000));
    }

    private String qrUrl(PaymentIntent intent) {
        String account = environment.getProperty("sepay.bank-account-number");
        String bank = environment.getProperty("sepay.bank-code");
        if (!hasText(account) || !hasText(bank)) return "/img/poster/QR.png";
        return UriComponentsBuilder.fromUriString("https://vietqr.app/img").queryParam("acc", account)
                .queryParam("bank", bank).queryParam("amount", normalizeVnd(intent.getExpectedAmount()).toPlainString())
                .queryParam("des", intent.getPaymentReference()).build().encode().toUriString();
    }

    private String extractPaymentReference(String... values) {
        for (String value : values) if (hasText(value)) {
            Matcher matcher = PAYMENT_REFERENCE.matcher(value.toUpperCase(Locale.ROOT));
            if (matcher.find()) return matcher.group().toUpperCase(Locale.ROOT);
        }
        return null;
    }

    private int availableComboStock(Combo combo, int selected) {
        return Math.max(0, combo.getQuantity() - combo.getReservedQuantity() + selected);
    }

    private BigDecimal normalizeVnd(BigDecimal value) { return value.setScale(0, RoundingMode.DOWN); }
    private ValidationResult invalid(Status status, String message) { return new ValidationResult(status, message); }
    private PaymentCompletionResult completion(Status status, Integer bookingId, String message) {
        return new PaymentCompletionResult(status, bookingId, message);
    }
    private boolean hasText(String value) { return value != null && !value.isBlank(); }
}
