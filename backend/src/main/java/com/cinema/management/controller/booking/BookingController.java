package com.cinema.management.controller.booking;

import com.cinema.management.model.dto.request.SePayWebhookRequest;
import com.cinema.management.model.dto.request.SelectConcessionsRequest;
import com.cinema.management.model.dto.request.SelectShowtimeRequest;
import com.cinema.management.model.dto.response.PendingPaymentResponse;
import com.cinema.management.model.entity.theater.Room;
import com.cinema.management.model.viewmodel.booking.SeatChoiceViewModel;
import com.cinema.management.service.booking.BookingService;
import com.cinema.management.service.booking.BookingSession;
import com.cinema.management.util.Vietnam;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.LocalDate;
import java.util.*;

@Controller
public class BookingController {
    private static final String HOLD_ID = BookingSession.HOLD_ID;
    private final BookingService bookings;
    private final Environment environment;
    public BookingController(BookingService bookings, Environment environment) {
        this.bookings = bookings;
        this.environment = environment;
    }

    @GetMapping("/booking")
    public String index(@RequestParam(required = false) Integer movieId,
                        @RequestParam(required = false) LocalDate date, Model model, HttpServletRequest request) {
        var schedule = bookings.getSchedule(movieId, date);
        if (schedule == null) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        // The schedule can exceed the servlet buffer before its POST form is
        // rendered. Persist the deferred CSRF token before response headers commit.
        CsrfToken csrf = (CsrfToken) request.getAttribute(CsrfToken.class.getName());
        if (csrf != null) csrf.getToken();
        model.addAttribute("booking", schedule);
        return "booking/index";
    }

    /** Fetched once the schedule is on screen, so the page does not wait for the seats to be counted. */
    @GetMapping("/booking/availability")
    @ResponseBody
    public List<BookingService.ShowtimeAvailability> availability(@RequestParam(required = false) Integer movieId) {
        return bookings.getAvailability(movieId);
    }

    /** With a showtime, as on the movie page, the customer goes straight on to its seats. */
    @GetMapping("/booking/select-showtime")
    public String selectShowtime(@RequestParam int movieId, @RequestParam(required = false) Integer showtimeId,
                                 HttpServletRequest request, Model model, RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return requireLogin(movieId, showtimeId, request, flash);
        if (!request.isUserInRole("KhachHang")) throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN);
        if (showtimeId != null) return openShowtime(userId, movieId, showtimeId, request, flash);
        var result = bookings.prepareShowtime(userId, movieId, currentHoldId(request));
        if (result.status() == BookingService.Status.PROCESSING) {
            flash.addFlashAttribute("pendingPaymentError", result.message());
            return "redirect:/account/profile";
        }
        if (result.status() == BookingService.Status.NOT_FOUND) throw notFound();
        if (result.status() == BookingService.Status.PAYMENT_PENDING) {
            return resumePayment(result.holdId(), result.paymentReference(), result.message(), request, flash);
        }
        request.getSession().setAttribute(HOLD_ID, result.holdId().toString());
        model.addAttribute("booking", result.model());
        return "booking/select-showtime";
    }

    @PostMapping({"/booking/select-showtime", "/Booking/SelectShowtime", "/Booking/select-showtime", "/booking/SelectShowtime"})
    public String selectShowtime(@ModelAttribute SelectShowtimeRequest form, HttpServletRequest request,
                                 RedirectAttributes flash) {
        return selectShowtimeInternal(form, request, flash, false);
    }

    @PostMapping({"/booking/select-showtime-from-schedule", "/Booking/SelectShowtimeFromSchedule", "/Booking/select-showtime-from-schedule", "/booking/SelectShowtimeFromSchedule"})
    public String selectShowtimeFromSchedule(@ModelAttribute SelectShowtimeRequest form,
                                             HttpServletRequest request, RedirectAttributes flash) {
        return selectShowtimeInternal(form, request, flash, true);
    }

    /** Where signing in leads to when the visitor had already picked a movie or a showtime. */
    @GetMapping("/booking/continue")
    public String continueBooking(@RequestParam(required = false) String selection,
                                  HttpServletRequest request, RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) {
            if (selection != null) flash.addAttribute("selection", selection);
            return "redirect:/account/login";
        }
        var picked = selection == null || selection.isBlank() ? null : BookingSession.takeSelection(request, selection).orElse(null);
        if (picked == null) {
            flash.addFlashAttribute("alertError", "Lựa chọn trước khi đăng nhập đã hết hạn. Vui lòng chọn lại suất chiếu.");
            return "redirect:/booking";
        }
        if (!"KhachHang".equals(request.getSession().getAttribute("UserRole"))) {
            flash.addFlashAttribute("alertError", "Chỉ tài khoản khách hàng được đặt vé.");
            return "redirect:/booking";
        }
        if (picked.showtimeId() == null) {
            flash.addAttribute("movieId", picked.movieId());
            return "redirect:/booking/select-showtime";
        }
        return openShowtime(userId, picked.movieId(), picked.showtimeId(), request, flash);
    }

    @GetMapping("/booking/select-showtime-from-schedule")
    public String selectShowtimeFromScheduleGet() {
        return "redirect:/booking";
    }

    @GetMapping("/booking/select-seats")
    public String selectSeats(HttpServletRequest request, Model model, RedirectAttributes flash) {
        UUID holdId = currentHoldId(request);
        var booking = bookings.getSeatSelectionView(holdId).orElse(null);
        if (booking == null) {
            flash.addFlashAttribute("alertError", "Phiên giữ chỗ không tồn tại hoặc đã hết hạn.");
            return "redirect:/booking";
        }
        model.addAttribute("booking", booking);
        var seatRows = new TreeMap<String, List<SeatChoiceViewModel>>();
        booking.getSeatChoices().stream()
                // Shorter codes first, so A10 comes after A9 and not after A1.
                .sorted(Comparator.comparingInt((SeatChoiceViewModel seat) -> seat.getSeatCode().length())
                        .thenComparing(SeatChoiceViewModel::getSeatCode))
                .forEach(seat -> seatRows.computeIfAbsent(seat.getSeatCode().substring(0, 1), key -> new ArrayList<>()).add(seat));
        model.addAttribute("seatRows", seatRows);
        // Couple seats are two columns wide and wrap, so only the other rows set the width of the map.
        model.addAttribute("seatColumns", seatRows.values().stream()
                .mapToInt(row -> (int) row.stream().filter(seat -> !"Couple".equals(seat.getSeatType())).count())
                .filter(count -> count > 1).max().orElse(10));
        return "booking/select-seats";
    }

    @PostMapping({"/booking/select-seats", "/Booking/SelectSeats", "/Booking/select-seats", "/booking/SelectSeats"})
    public String selectSeatsPost() {
        // The next page looks at the hold and its seats anyway, and leads back here if something is missing.
        return "redirect:/booking/select-concessions";
    }

    @PostMapping({"/booking/hold-seat", "/Booking/HoldSeat", "/Booking/hold-seat", "/booking/HoldSeat"})
    @ResponseBody
    public ResponseEntity<?> holdSeat(@RequestParam int seatId, @RequestParam boolean select,
                                      @RequestParam(required = false) Integer showtimeId,
                                      HttpServletRequest request) {
        // Another tab may have moved this booking to another showtime in the same room.
        var session = request.getSession(false);
        Object selected = session == null ? null : session.getAttribute(BookingSession.SHOWTIME_ID);
        if (showtimeId != null && selected != null && !showtimeId.equals(selected)) {
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(Map.of("message", "Bạn đã đổi suất chiếu ở một tab khác."));
        }
        Integer customer = currentUserId(request);
        if (customer == null || !request.isUserInRole("KhachHang")) {
            return response(BookingService.Status.UNAUTHORIZED, "Vui lòng đăng nhập lại để chọn ghế.");
        }
        var result = bookings.updateSeat(currentHoldId(request), seatId, select, customer, showtimeId);
        if (result.status() == BookingService.Status.SUCCESS) {
            return ResponseEntity.ok(Map.of("selected", result.selected()));
        }
        return response(result.status(), result.message());
    }

    @PostMapping({"/booking/update-combo-hold", "/Booking/UpdateComboHold", "/Booking/update-combo-hold", "/booking/UpdateComboHold"})
    @ResponseBody
    public ResponseEntity<?> updateComboHold(@RequestParam int comboId, @RequestParam int change,
                                             HttpServletRequest request) {
        var result = bookings.updateCombo(currentHoldId(request), comboId, change);
        if (result.status() == BookingService.Status.SUCCESS) {
            return ResponseEntity.ok(Map.of("quantity", result.quantity(), "stockQuantity", result.stockQuantity()));
        }
        if (result.status() == BookingService.Status.CONFLICT) {
            // Lets the page show what is really left.
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", result.message(),
                    "quantity", result.quantity(), "stockQuantity", result.stockQuantity()));
        }
        return response(result.status(), result.message());
    }

    @PostMapping({"/booking/clear-combo-holds", "/Booking/ClearComboHolds", "/Booking/clear-combo-holds", "/booking/ClearComboHolds"})
    @ResponseBody
    public ResponseEntity<?> clearComboHolds(HttpServletRequest request) {
        var result = bookings.clearCombos(currentHoldId(request));
        return result.status() == BookingService.Status.SUCCESS
                ? ResponseEntity.ok(Map.of("cleared", true)) : response(result.status(), result.message());
    }

    @GetMapping("/booking/select-concessions")
    public String selectConcessions(HttpServletRequest request, Model model, RedirectAttributes flash) {
        var booking = bookings.getBookingView(currentHoldId(request), true).orElse(null);
        if (booking == null) {
            flash.addFlashAttribute("alertError", "Phiên giữ chỗ đã hết hạn hoặc chưa chọn ghế.");
            return "redirect:/booking/select-seats";
        }
        model.addAttribute("booking", booking);
        return "booking/select-concessions";
    }

    @PostMapping({"/booking/select-concessions", "/Booking/SelectConcessions", "/Booking/select-concessions", "/booking/SelectConcessions"})
    public String selectConcessions(@ModelAttribute SelectConcessionsRequest ignored) {
        return "redirect:/booking/checkout";
    }

    @GetMapping("/booking/checkout")
    public String checkout(HttpServletRequest request, Model model, RedirectAttributes flash) {
        var booking = bookings.getCheckoutView(currentHoldId(request)).orElse(null);
        if (booking == null) {
            flash.addFlashAttribute("alertError", "Phiên giữ chỗ đã hết hạn hoặc chưa chọn ghế.");
            return "redirect:/booking";
        }
        model.addAttribute("booking", booking);
        return "booking/checkout";
    }

    @PostMapping({"/booking/start-payment", "/Booking/StartPayment", "/Booking/start-payment", "/booking/StartPayment"})
    public String startPayment(HttpServletRequest request, RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        var result = bookings.startPayment(userId, currentHoldId(request));
        if (result.status() != BookingService.Status.SUCCESS) {
            flash.addFlashAttribute("paymentError", result.message());
            return result.status() == BookingService.Status.EXPIRED
                    ? "redirect:/booking" : "redirect:/booking/checkout";
        }
        request.getSession().setAttribute("PaymentReference", result.paymentReference());
        request.getSession().setAttribute("PaymentExpiresAtUtc", result.expiresAt().toString());
        return "redirect:/booking/payment";
    }

    @GetMapping({"/booking/payment", "/Booking/Payment", "/Booking/payment", "/booking/Payment"})
    public String payment(HttpServletRequest request, Model model, RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        String reference = sessionString(request, "PaymentReference");
        if (!hasText(reference)) {
            // Another browser, or a new session: the order belongs to the account, so look it up there.
            var open = bookings.resumePayment(userId, null);
            if (open.bookingId() != null) return paid(open.bookingId(), request, flash);
            if (open.status() == BookingService.Status.PROCESSING) {
                flash.addFlashAttribute("pendingPaymentError", open.message());
                return "redirect:/account/profile";
            }
            if (open.holdId() == null) return "redirect:/booking/checkout";
            reference = open.paymentReference();
            request.getSession().setAttribute(HOLD_ID, open.holdId().toString());
            request.getSession().setAttribute("PaymentReference", reference);
        }
        var result = bookings.getPaymentPage(userId, reference);
        if (result.status() == BookingService.Status.PROCESSING) {
            flash.addFlashAttribute("pendingPaymentError", result.message());
            return "redirect:/account/profile";
        }
        if (result.bookingId() != null) {
            clearBookingSession(request);
            return "redirect:/booking/payment-success?bookingId=" + result.bookingId();
        }
        if (result.status() != BookingService.Status.SUCCESS) {
            clearBookingSession(request);
            flash.addFlashAttribute("alertError", result.message());
            return "redirect:/booking";
        }
        request.getSession().setAttribute("PaymentExpiresAtUtc", result.model().getExpiresAtUtc().toString());
        model.addAttribute("payment", result.model());
        return "booking/payment";
    }

    /** Loaded by pages after they are shown, so that public pages stay free of personal data and extra queries. */
    @GetMapping("/booking/pending-payment")
    @ResponseBody
    public ResponseEntity<PendingPaymentResponse> pendingPayment(HttpServletRequest request) {
        Integer userId = currentUserId(request);
        if (userId == null || !request.isUserInRole("KhachHang")) return ResponseEntity.noContent().build();
        return bookings.findPendingPayment(userId)
                .map(order -> ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(order))
                .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/booking/resume-payment")
    public String resumePayment(@RequestParam String paymentReference, HttpServletRequest request,
                                RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        var result = bookings.resumePayment(userId, paymentReference);
        if (result.bookingId() != null) return paid(result.bookingId(), request, flash);
        if (result.status() != BookingService.Status.SUCCESS) {
            flash.addFlashAttribute("pendingPaymentError", result.message());
            return "redirect:/account/profile";
        }
        return resumePayment(result.holdId(), result.paymentReference(), null, request, flash);
    }

    /** Back to seats that are held but not ordered yet, also from a new session or another device. */
    @PostMapping("/booking/resume-hold")
    public String resumeHold(@RequestParam UUID holdId, HttpServletRequest request, RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        var result = bookings.resumeHold(userId, holdId);
        if (result.status() == BookingService.Status.SUCCESS || result.status() == BookingService.Status.PAYMENT_PENDING) {
            String next = afterSelection(result, new SelectShowtimeRequest(), request, flash, null);
            return result.status() == BookingService.Status.SUCCESS ? "redirect:/booking/checkout" : next;
        }
        flash.addFlashAttribute("pendingPaymentError", result.message());
        return "redirect:/account/profile";
    }

    @PostMapping("/booking/cancel-hold")
    public String cancelHold(@RequestParam UUID holdId, HttpServletRequest request, RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        var result = bookings.cancelBooking(userId, holdId);
        if (result.bookingId() != null) return paid(result.bookingId(), request, flash);
        if (result.status() == BookingService.Status.SUCCESS) {
            if (holdId.equals(currentHoldId(request))) clearBookingSession(request);
            flash.addFlashAttribute("successMessage", "Đã hủy đơn, ghế và combo đã được hoàn lại.");
        } else {
            flash.addFlashAttribute("pendingPaymentError",
                    result.message() == null ? "Đơn này đã hết hạn hoặc đã hủy." : result.message());
        }
        return "redirect:/account/profile";
    }

    @PostMapping("/booking/cancel-payment")
    public String cancelPayment(@RequestParam String paymentReference, HttpServletRequest request,
                                RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        var result = bookings.cancelPayment(userId, paymentReference);
        if (result.bookingId() != null) return paid(result.bookingId(), request, flash);
        if (result.status() == BookingService.Status.SUCCESS) {
            if (paymentReference.equals(sessionString(request, "PaymentReference"))) clearBookingSession(request);
            flash.addFlashAttribute("successMessage", "Đã hủy đơn, ghế và combo đã được hoàn lại.");
        } else {
            flash.addFlashAttribute("pendingPaymentError", result.message());
        }
        return "redirect:/account/profile";
    }

    private String paid(int bookingId, HttpServletRequest request, RedirectAttributes flash) {
        clearBookingSession(request);
        flash.addAttribute("bookingId", bookingId);
        return "redirect:/booking/payment-success";
    }

    @PostMapping({"/booking/complete-dev-payment", "/Booking/CompleteDevPayment", "/Booking/complete-dev-payment", "/booking/CompleteDevPayment"})
    public String completeDevPayment(@RequestParam String paymentReference,
                                     HttpServletRequest request, RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        if (!isDevelopment()) throw notFound();
        if (!Objects.equals(paymentReference, sessionString(request, "PaymentReference"))) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Mã thanh toán không hợp lệ.");
        }
        var result = bookings.completeDevelopmentPayment(userId, paymentReference);
        if (result.status() != BookingService.Status.SUCCESS || result.bookingId() == null) {
            flash.addFlashAttribute("paymentError", result.message());
            return "redirect:/booking/payment";
        }
        clearBookingSession(request);
        flash.addFlashAttribute("paymentSuccess", "Thanh toán thành công.");
        return "redirect:/booking/payment-success?bookingId=" + result.bookingId();
    }

    @GetMapping({"/booking/payment-status", "/Booking/PaymentStatus", "/Booking/payment-status", "/booking/PaymentStatus"})
    @ResponseBody
    public ResponseEntity<?> paymentStatus(@RequestParam String paymentReference, HttpServletRequest request) {
        Integer userId = currentUserId(request);
        if (userId == null || !hasText(paymentReference)) {
            return ResponseEntity.badRequest().body(Map.of("status", "Invalid"));
        }
        var result = bookings.getPaymentStatus(userId, paymentReference);
        if (result.status() == BookingService.Status.NOT_FOUND) {
            return ResponseEntity.status(404).body(Map.of("status", "NotFound"));
        }
        String status = switch (result.status()) {
            case SUCCESS -> "Success";
            case PROCESSING -> "Processing";
            case EXPIRED -> "Expired";
            default -> "Pending";
        };
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("status", status);
        body.put("bookingId", result.bookingId());
        return ResponseEntity.ok(body);
    }

    @GetMapping("/booking/booking-expired")
    public String bookingExpired(HttpServletRequest request, RedirectAttributes flash) {
        UUID holdId = currentHoldId(request);
        var state = bookings.getHoldState(holdId);
        if (state.status() == BookingService.Status.PAYMENT_PENDING) return "redirect:/booking/payment";
        if (state.status() == BookingService.Status.SUCCESS) {
            return state.showtimeId() == null
                    ? "redirect:/booking/select-showtime?movieId=" + state.movieId()
                    : "redirect:/booking/select-seats";
        }
        bookings.expireHold(holdId);
        clearBookingSession(request);
        flash.addFlashAttribute("alertError", "Phiên giữ chỗ 10 phút đã hết hạn. Ghế và combo đã được hoàn lại.");
        return "redirect:/booking";
    }

    @PostMapping({"/booking/cancel-booking", "/Booking/CancelBooking", "/Booking/cancel-booking", "/booking/CancelBooking"})
    public String cancelBooking(HttpServletRequest request, RedirectAttributes flash) {
        var result = bookings.cancelBooking(currentUserId(request), currentHoldId(request));
        if (result.bookingId() != null) return paid(result.bookingId(), request, flash);
        if (result.status() == BookingService.Status.CONFLICT) {
            flash.addFlashAttribute("paymentError", result.message());
            return "redirect:/booking/payment";
        }
        clearBookingSession(request);
        flash.addFlashAttribute("bookingMessage", "Đã hủy quá trình đặt vé và hoàn lại ghế/combo.");
        return "redirect:/home";
    }

    @GetMapping({"/booking/payment-success", "/Booking/PaymentSuccess", "/Booking/payment-success", "/booking/PaymentSuccess"})
    public String paymentSuccess(@RequestParam int bookingId, HttpServletRequest request, Model model) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        var booking = bookings.getCompletedBooking(userId, bookingId).orElseThrow(this::notFound);
        model.addAttribute("booking", booking);
        model.addAttribute("bookedAt", Vietnam.moment(booking.getBookingDate()));
        if (!booking.getTickets().isEmpty()) {
            var showtime = booking.getTickets().getFirst().getShowtime();
            model.addAttribute("showDate", Vietnam.date(showtime.getDate()));
            model.addAttribute("format", Room.formatOf(showtime.getRoom().getRoomName()));
        }
        return "booking/payment-success";
    }

    private String selectShowtimeInternal(SelectShowtimeRequest form, HttpServletRequest request,
                                          RedirectAttributes flash, boolean requireFuture) {
        Integer userId = currentUserId(request);
        if (userId == null) {
            return requireLogin(form.getMovieId(), form.getShowtimeId() > 0 ? form.getShowtimeId() : null, request, flash);
        }
        if (!request.isUserInRole("KhachHang")) throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN);
        var result = bookings.selectShowtime(userId, currentHoldId(request), form, requireFuture);
        return afterSelection(result, form, request, flash, requireFuture ? "redirect:/booking"
                : "redirect:/booking/select-showtime?movieId=" + form.getMovieId());
    }

    /** Never moves on to another showtime by itself: a full or unavailable one leads back to the movie's schedule. */
    private String openShowtime(int userId, int movieId, int showtimeId, HttpServletRequest request,
                                RedirectAttributes flash) {
        String schedule = "redirect:/booking?movieId=" + movieId;
        if (bookings.isSoldOut(userId, showtimeId)) {
            flash.addFlashAttribute("alertError", "Suất chiếu bạn chọn đã hết ghế. Vui lòng chọn suất khác.");
            return schedule;
        }
        var form = new SelectShowtimeRequest();
        form.setMovieId(movieId);
        form.setShowtimeId(showtimeId);
        return afterSelection(bookings.selectShowtime(userId, currentHoldId(request), form, true),
                form, request, flash, schedule);
    }

    private String afterSelection(BookingService.ShowtimeSelectionResult result, SelectShowtimeRequest form,
                                  HttpServletRequest request, RedirectAttributes flash, String failure) {
        if (result.status() == BookingService.Status.PAYMENT_PENDING) {
            return resumePayment(result.holdId(), result.paymentReference(), result.message(), request, flash);
        }
        if (result.status() != BookingService.Status.SUCCESS) {
            flash.addFlashAttribute("alertError", result.message());
            return failure;
        }
        request.getSession().setAttribute(HOLD_ID, result.holdId().toString());
        request.getSession().setAttribute("SelectedShowtimeId", result.showtimeId());
        request.getSession().setAttribute("SelectedMovieId", result.movieId());
        request.getSession().setAttribute("SelectedFormat", result.format());
        request.getSession().setAttribute("SelectedDate", result.date());
        request.getSession().setAttribute("SelectedTime", result.time());
        if (hasText(form.getOfferCode())) request.getSession().setAttribute("SelectedOfferCode", form.getOfferCode().trim().toUpperCase());
        else request.getSession().removeAttribute("SelectedOfferCode");
        request.getSession().removeAttribute("SelectedSeats");
        request.getSession().removeAttribute("SelectedConcessions");
        return "redirect:/booking/select-seats";
    }

    /** The hold may come from another browser of this customer; keeping its id here lets them cancel it from this one. */
    private String resumePayment(UUID holdId, String paymentReference, String message,
                                 HttpServletRequest request, RedirectAttributes flash) {
        request.getSession().setAttribute(HOLD_ID, holdId.toString());
        request.getSession().setAttribute("PaymentReference", paymentReference);
        if (message != null) flash.addFlashAttribute("paymentError", message);
        return "redirect:/booking/payment";
    }

    /** Only ids are kept, in the session; no seats are held and no countdown starts before signing in. */
    private String requireLogin(int movieId, Integer showtimeId, HttpServletRequest request, RedirectAttributes flash) {
        flash.addAttribute("selection", BookingSession.remember(request, movieId, showtimeId));
        flash.addFlashAttribute("alertError", "Vui lòng đăng nhập hoặc đăng ký tài khoản trước khi đặt vé.");
        return "redirect:/account/login";
    }

    private ResponseEntity<?> response(BookingService.Status status, String message) {
        int code = switch (status) {
            case NOT_FOUND -> 404;
            case CONFLICT, EXPIRED -> 409;
            case UNAUTHORIZED -> 401;
            default -> 400;
        };
        return ResponseEntity.status(code).body(Map.of("message", message == null ? "Yêu cầu không hợp lệ." : message));
    }

    private Integer currentUserId(HttpServletRequest request) { return BookingSession.userId(request); }

    private UUID currentHoldId(HttpServletRequest request) { return BookingSession.holdId(request); }

    private String sessionString(HttpServletRequest request, String key) {
        var session = request.getSession(false);
        Object value = session == null ? null : session.getAttribute(key);
        return value == null ? null : value.toString();
    }

    private void clearBookingSession(HttpServletRequest request) {
        BookingSession.clearBooking(request.getSession(false));
    }

    private boolean isDevelopment() {
        return Arrays.stream(environment.getActiveProfiles())
                .anyMatch(profile -> profile.equalsIgnoreCase("dev") || profile.equalsIgnoreCase("development"));
    }

    private boolean hasText(String value) { return value != null && !value.isBlank(); }
    private org.springframework.web.server.ResponseStatusException notFound() {
        return new org.springframework.web.server.ResponseStatusException(HttpStatus.NOT_FOUND);
    }
}
