package com.cinema.management.service.payment;

import com.cinema.management.repository.payment.UnmatchedPaymentRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Knows whether the database already has the table for unmatched transfers, which somebody has to create by hand.
 * Without it no transfer can be under review, so customers can go on paying instead of seeing an error.
 */
@Component
public class UnmatchedPaymentTable {
    private static final Logger log = LoggerFactory.getLogger(UnmatchedPaymentTable.class);

    private final UnmatchedPaymentRepository payments;
    private final TransactionTemplate reading;
    private volatile boolean present = true;
    private volatile boolean confirmed;

    public UnmatchedPaymentTable(UnmatchedPaymentRepository payments, PlatformTransactionManager transactions) {
        this.payments = payments;
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
    }

    public boolean isPresent() { return present; }

    /** Notices the table within a minute of its creation, without a restart. */
    @PostConstruct
    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    public void check() {
        if (confirmed) return;
        try {
            reading.executeWithoutResult(status -> payments.existsBySePayTransactionId(0L));
            if (!present) log.info("Table UnmatchedPayments has been created.");
            present = true;
            confirmed = true;
        } catch (InvalidDataAccessResourceUsageException missing) {
            if (present) {
                log.error("Table UnmatchedPayments is missing, so transfers that match no order cannot be kept for staff. "
                        + "Run database/migrations/20261231-add-unmatched-payments.sql on this database.");
            }
            present = false;
        } catch (RuntimeException unavailable) {
            log.warn("Could not look for table UnmatchedPayments ({})", unavailable.getClass().getSimpleName());
        }
    }
}
