package com.cinema.management.repository.payment;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.payment.UnmatchedPayment;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface UnmatchedPaymentRepository extends JpaRepository<UnmatchedPayment, Integer> {
    boolean existsBySePayTransactionId(Long sePayTransactionId);
    long countByResolvedAtUtcIsNull();
    boolean existsByPaymentIntentPaymentIntentIdAndResolvedAtUtcIsNull(Integer paymentIntentId);

    @EntityGraph(attributePaths = {"paymentIntent.user", "paymentIntent.movie"})
    List<UnmatchedPayment> findByResolvedAtUtcIsNullOrderByReceivedAtUtcAsc(Limit limit);

    @EntityGraph(attributePaths = {"paymentIntent.user", "paymentIntent.movie", "resolvedBy"})
    List<UnmatchedPayment> findByResolvedAtUtcIsNotNullOrderByResolvedAtUtcDesc(Limit limit);

    /** Returns 0 when someone else has already settled it, so the first note is never overwritten. */
    @Modifying
    @Query("""
            update UnmatchedPayment p set p.resolvedAtUtc = :now, p.resolvedBy = :staff, p.resolutionNote = :note
            where p.unmatchedPaymentId = :id and p.resolvedAtUtc is null
            """)
    int resolve(@Param("id") Integer id, @Param("staff") User staff, @Param("note") String note, @Param("now") Instant now);
}
