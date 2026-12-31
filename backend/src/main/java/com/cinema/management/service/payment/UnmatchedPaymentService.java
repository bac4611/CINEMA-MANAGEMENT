package com.cinema.management.service.payment;

import com.cinema.management.model.dto.request.SePayWebhookRequest;
import com.cinema.management.model.entity.payment.PaymentIntent;
import com.cinema.management.model.entity.payment.UnmatchedPayment;
import com.cinema.management.repository.account.UserRepository;
import com.cinema.management.repository.payment.UnmatchedPaymentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/** Keeps every transfer that did not become tickets until staff have settled it. */
@Service
public class UnmatchedPaymentService {
    private static final Logger log = LoggerFactory.getLogger(UnmatchedPaymentService.class);
    private static final Limit OPEN_LIMIT = Limit.of(200);
    private static final Limit RESOLVED_LIMIT = Limit.of(20);

    private final UnmatchedPaymentRepository payments;
    private final UserRepository users;
    private final UnmatchedPaymentTable table;

    public UnmatchedPaymentService(UnmatchedPaymentRepository payments, UserRepository users, UnmatchedPaymentTable table) {
        this.payments = payments;
        this.users = users;
        this.table = table;
    }

    /** Runs in the webhook's transaction: SePay only hears "received" once the transfer is stored. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(SePayWebhookRequest request, PaymentIntent intent, UnmatchedPayment.Reason reason) {
        // SePay repeats a notification until it gets an answer.
        if (payments.existsBySePayTransactionId(request.getId())) return;
        UnmatchedPayment payment = new UnmatchedPayment();
        payment.setSePayTransactionId(request.getId());
        payment.setPaymentIntent(intent);
        payment.setAmount(request.getTransferAmount());
        payment.setReason(reason);
        payment.setTransferContent(request.getContent());
        payment.setBankReferenceCode(request.getReferenceCode());
        payment.setReceivedAtUtc(Instant.now());
        payments.save(payment);
        log.warn("Transfer {} did not become tickets: {}", request.getId(), reason);
    }

    @Transactional(readOnly = true)
    public List<UnmatchedPayment> findOpen() {
        return payments.findByResolvedAtUtcIsNullOrderByReceivedAtUtcAsc(OPEN_LIMIT);
    }

    @Transactional(readOnly = true)
    public List<UnmatchedPayment> findRecentlyResolved() {
        return payments.findByResolvedAtUtcIsNotNullOrderByResolvedAtUtcDesc(RESOLVED_LIMIT);
    }

    /** Money arrived for this order that staff still have to look at. */
    @Transactional(readOnly = true)
    public boolean isUnderReview(int paymentIntentId) {
        return table.isPresent() && payments.existsByPaymentIntentPaymentIntentIdAndResolvedAtUtcIsNull(paymentIntentId);
    }

    /** False while the database lacks the table; queries must then not mention it. */
    public boolean isAvailable() { return table.isPresent(); }

    @Transactional(readOnly = true)
    public long countOpen() {
        return payments.countByResolvedAtUtcIsNull();
    }

    /** Returns false when the payment does not exist or has already been settled. */
    @Transactional
    public boolean resolve(int paymentId, int staffId, String note) {
        return payments.resolve(paymentId, users.getReferenceById(staffId), note, Instant.now()) == 1;
    }
}
