package com.cinema.management.repository.booking;
import com.cinema.management.model.entity.booking.BookingComboHold;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.UUID;
public interface BookingComboHoldRepository
        extends JpaRepository<BookingComboHold, BookingComboHold.Key> {
    List<BookingComboHold> findByBookingHoldId(UUID bookingHoldId);
    /** One DELETE for the whole hold; entities already loaded in this transaction are not detached. */
    @Modifying(flushAutomatically = true)
    @Query("delete from BookingComboHold h where h.bookingHoldId = :holdId")
    void deleteByBookingHoldId(@Param("holdId") UUID bookingHoldId);
}

