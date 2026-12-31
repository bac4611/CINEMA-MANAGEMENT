package com.cinema.management.repository.payment;

import com.cinema.management.model.entity.payment.PaymentIntent;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.*;

public interface PaymentIntentRepository extends JpaRepository<PaymentIntent, Integer> {

    interface PaymentState {
        PaymentIntent getIntent();
        boolean isUnderReview();
    }

    // Read the review flag in the same statement as the payment, including on each status poll.
    String SELECT_STATE = """
            select p as intent, case when exists (select 1 from UnmatchedPayment u
                where u.paymentIntent = p and u.resolvedAtUtc is null)
                then true else false end as underReview from PaymentIntent p
            """;
    // For a database that does not have the table of unmatched transfers yet.
    String SELECT_WITHOUT_REVIEW = "select p as intent, false as underReview from PaymentIntent p ";
    String PAGE_DETAILS = """
             join fetch p.user left join fetch p.bookingHold h left join fetch h.movie
            left join fetch h.showtime s left join fetch s.room
            """;
    String OWN_REFERENCE = " where p.paymentReference = :reference and p.user.userId = :userId";

    @Query(SELECT_STATE + PAGE_DETAILS + OWN_REFERENCE)
    Optional<PaymentState> findPaymentPageByReferenceAndUserId(@Param("reference") String reference,
                                                              @Param("userId") Integer userId);

    @Query(SELECT_WITHOUT_REVIEW + PAGE_DETAILS + OWN_REFERENCE)
    Optional<PaymentState> findPaymentPageWithoutReview(@Param("reference") String reference,
                                                        @Param("userId") Integer userId);

    @Query(SELECT_WITHOUT_REVIEW + OWN_REFERENCE)
    Optional<PaymentState> findPaymentStateWithoutReview(@Param("reference") String reference,
                                                         @Param("userId") Integer userId);

    @Query(SELECT_STATE + OWN_REFERENCE)
    Optional<PaymentState> findPaymentState(@Param("reference") String reference, @Param("userId") Integer userId);

    /** The order this customer can still pay, on whatever device it was started. */
    @EntityGraph(attributePaths = {"bookingHold.movie", "bookingHold.showtime.room"})
    @Query("""
            select p from PaymentIntent p where p.user.userId = :userId and p.bookingHold.user.userId = :userId
              and p.status in ('Pending', 'Processing') and p.bookingHold.status in ('PaymentPending', 'Processing')
              and p.expiresAtUtc > :now and p.bookingHold.expiresAtUtc > :now
            order by p.paymentIntentId desc
            """)
    List<PaymentIntent> findOpenByUserId(@Param("userId") Integer userId, @Param("now") Instant now, Limit limit);
    @Query("""
            select p.paymentReference from PaymentIntent p where p.user.userId = :userId and p.bookingHold.user.userId = :userId
              and p.status in ('Pending', 'Processing') and p.bookingHold.status in ('PaymentPending', 'Processing')
              and p.expiresAtUtc > :now and p.bookingHold.expiresAtUtc > :now
            order by p.paymentIntentId desc
            """)
    List<String> findOpenReferencesByUserId(@Param("userId") Integer userId, @Param("now") Instant now, Limit limit);
    @Query("""
            select p.paymentReference from PaymentIntent p where p.bookingHold.bookingHoldId = :holdId
            order by p.paymentIntentId desc
            """)
    List<String> findReferencesByHoldId(@Param("holdId") UUID holdId, Limit limit);
    Optional<PaymentIntent> findByPaymentReference(String paymentReference);
    Optional<PaymentIntent> findBySePayTransactionId(Long sePayTransactionId);
    Optional<PaymentIntent> findByBookingHoldBookingHoldId(UUID bookingHoldId);
    Optional<PaymentIntent> findByBookingHoldBookingHoldIdAndStatus(UUID bookingHoldId, String status);
    boolean existsBySePayTransactionIdAndPaymentIntentIdNot(Long transactionId, Integer paymentIntentId);
    boolean existsByPaymentReference(String paymentReference);
    List<PaymentIntent> findByStatusAndExpiresAtUtcBefore(String status, Instant expiresAtUtc);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from PaymentIntent p where p.paymentReference = :reference")
    Optional<PaymentIntent> findByPaymentReferenceForUpdate(
            @Param("reference") String paymentReference);
}

