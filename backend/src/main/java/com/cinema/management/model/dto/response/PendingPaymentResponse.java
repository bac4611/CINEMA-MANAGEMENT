package com.cinema.management.model.dto.response;

import java.math.BigDecimal;
import java.util.List;

/** The customer's own unpaid order, for the profile and the reminder on public pages. */
public record PendingPaymentResponse(String paymentReference, String movieTitle, String posterUrl, String date,
                                     String time, String roomName, String format, List<String> seats,
                                     List<Item> combos, BigDecimal totalAmount, long remainingMillis,
                                     boolean underReview) {
    public record Item(String name, int quantity) { }
}
