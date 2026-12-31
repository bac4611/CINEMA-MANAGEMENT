package com.cinema.management.model.dto.response;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * The customer's own unpaid order, for the profile and the reminder on public pages. It has a payment reference once
 * the payment has started; before that only seats are held and the hold id leads back to them.
 */
public record PendingPaymentResponse(String paymentReference, UUID holdId, String movieTitle, String posterUrl, String date,
                                     String time, String roomName, String format, List<String> seats,
                                     List<Item> combos, BigDecimal totalAmount, long remainingMillis,
                                     boolean underReview) {
    public record Item(String name, int quantity) { }
}
