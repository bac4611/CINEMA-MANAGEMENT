package com.cinema.management.model.entity.payment;

import com.cinema.management.model.entity.account.User;
import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;

/** Money that arrived by bank transfer but did not become tickets; staff refund it or settle it by hand. */
@Entity
@Table(name = "UnmatchedPayments")
@Getter @Setter @NoArgsConstructor
public class UnmatchedPayment {
    @Getter @RequiredArgsConstructor
    public enum Reason {
        NO_CODE("Không có mã đơn"),
        WRONG_AMOUNT("Sai số tiền"),
        LATE("Hết giờ hoặc đã hủy"),
        DUPLICATE("Chuyển trùng"),
        NOT_BOOKED("Không tạo được vé");

        private final String label;
    }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "UnmatchedPaymentID")
    private Integer unmatchedPaymentId;
    @Column(name = "SePayTransactionID", nullable = false, unique = true)
    private Long sePayTransactionId;
    /** The order the transfer names; null when it has no known code. */
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "PaymentIntentID")
    private PaymentIntent paymentIntent;
    @Column(nullable = false, precision = 18, scale = 2)
    private BigDecimal amount;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 20)
    private Reason reason;
    @Lob private String transferContent;
    private String bankReferenceCode;
    @Column(nullable = false)
    private Instant receivedAtUtc;
    private Instant resolvedAtUtc;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "ResolvedByUserID")
    private User resolvedBy;
    @Column(length = 300)
    private String resolutionNote;
}
