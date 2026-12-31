package com.cinema.management.service.booking;

import com.cinema.management.model.dto.request.SePayWebhookRequest;
import com.cinema.management.model.dto.request.SelectShowtimeRequest;
import com.cinema.management.model.dto.response.PendingPaymentResponse;
import com.cinema.management.model.entity.booking.Booking;
import com.cinema.management.model.viewmodel.booking.BookingSchedulePageViewModel;
import com.cinema.management.model.viewmodel.booking.BookingViewModel;
import com.cinema.management.model.viewmodel.booking.PaymentPageViewModel;
import com.cinema.management.repository.booking.projection.SeatHolderData;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BookingService {
    /** Without seat availability, which the page asks for separately so that it can be shown at once. */
    BookingSchedulePageViewModel getSchedule(Integer movieId, LocalDate date);
    List<ShowtimeAvailability> getAvailability(Integer movieId);
    ShowtimePageResult prepareShowtime(int userId, int movieId, UUID currentHoldId);
    ShowtimeSelectionResult selectShowtime(int userId, UUID currentHoldId,
                                           SelectShowtimeRequest request, boolean requireFutureShowtime);
    /** For a showtime picked earlier, such as before signing in. An unpaid order comes first, so it answers no then. */
    boolean isSoldOut(int userId, int showtimeId);
    Optional<BookingViewModel> getSeatSelectionView(UUID holdId);
    /** The showtime whose seats this hold is choosing; empty once the hold is paid for, over or replaced. */
    Optional<SeatWatch> findSeatWatch(UUID holdId);
    List<SeatHolderData> getSeatHolders(int showtimeId);
    Optional<BookingViewModel> getBookingView(UUID holdId, boolean requireSeats);
    Optional<BookingViewModel> getCheckoutView(UUID holdId);
    SeatHoldResult updateSeat(UUID holdId, int seatId, boolean select);
    SeatHoldResult updateSeat(UUID holdId, int seatId, boolean select, Integer userId, Integer showtimeId);
    ComboHoldResult updateCombo(UUID holdId, int comboId, int change);
    ValidationResult clearCombos(UUID holdId);
    PaymentIntentResult startPayment(int userId, UUID holdId);
    PaymentViewResult getPaymentPage(int userId, String paymentReference);
    PaymentCompletionResult completeDevelopmentPayment(int userId, String paymentReference);
    WebhookResult processSePayWebhook(SePayWebhookRequest request, String rawPayload);
    PaymentStatusResult getPaymentStatus(int userId, String paymentReference);
    /** An order waiting for its payment or, if there is none, the seats this customer is holding. */
    Optional<PendingPaymentResponse> findPendingPayment(int userId);
    /** Finds held seats again on any device, with their original expiry. */
    ShowtimeSelectionResult resumeHold(int userId, UUID holdId);
    /** Finds the order again on any device, without renewing or creating anything. No reference: the open order. */
    ResumeResult resumePayment(int userId, String paymentReference);
    CancelResult cancelPayment(int userId, String paymentReference);
    HoldState getHoldState(UUID holdId);
    void expireHold(UUID holdId);
    /** Cancels whatever this browser is booking, unless it has been paid for. */
    CancelResult cancelBooking(Integer userId, UUID holdId);
    Optional<Booking> getCompletedBooking(int userId, int bookingId);
    Optional<String> findPendingPaymentReference(UUID holdId, Integer userId);

    enum Status { SUCCESS, INVALID, NOT_FOUND, EXPIRED, CONFLICT, UNAUTHORIZED, PAYMENT_PENDING, PROCESSING }
    record ShowtimeAvailability(int showtimeId, int remainingSeats, String label, boolean low, boolean soldOut) { }
    record ValidationResult(Status status, String message) { }
    record ShowtimePageResult(Status status, BookingViewModel model, UUID holdId,
                              String paymentReference, String message) { }
    record ShowtimeSelectionResult(Status status, UUID holdId, int movieId, int showtimeId,
                                   String format, String date, String time, String paymentReference,
                                   String message) { }
    record SeatHoldResult(Status status, boolean selected, String message) { }
    record ComboHoldResult(Status status, int quantity, int stockQuantity, String message) { }
    record PaymentIntentResult(Status status, String paymentReference, Instant expiresAt, String message) { }
    record PaymentViewResult(Status status, PaymentPageViewModel model, Integer bookingId, String message) { }
    record PaymentCompletionResult(Status status, Integer bookingId, String message) { }
    record WebhookResult(Status status, String message) { }
    record PaymentStatusResult(Status status, Integer bookingId) { }
    record ResumeResult(Status status, UUID holdId, String paymentReference, Integer bookingId, String message) { }
    /** A booking id means that the order had already been paid and nothing was cancelled. */
    record CancelResult(Status status, Integer bookingId, String message) { }
    record SeatWatch(int showtimeId, Integer userId, Instant expiresAtUtc) { }
    record HoldState(Status status, Integer movieId, Integer showtimeId) { }
}
