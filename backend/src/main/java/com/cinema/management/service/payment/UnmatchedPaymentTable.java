package com.cinema.management.service.payment;

import com.cinema.management.repository.payment.UnmatchedPaymentRepository;
import com.cinema.management.service.ManualTable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

/** Without it no transfer can be under review, so customers can go on paying instead of seeing an error. */
@Component
public class UnmatchedPaymentTable extends ManualTable {
    public UnmatchedPaymentTable(UnmatchedPaymentRepository payments, PlatformTransactionManager transactions) {
        super("Table UnmatchedPayments", "V20261231.1__unmatched_payments.sql",
                "transfers that match no order cannot be kept for staff",
                () -> payments.existsBySePayTransactionId(0L), transactions);
    }
}
