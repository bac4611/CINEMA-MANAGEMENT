package com.cinema.management.repository.announcement;

import com.cinema.management.model.entity.announcement.AnnouncementRecipient;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface AnnouncementRecipientRepository extends JpaRepository<AnnouncementRecipient, AnnouncementRecipient.Key> {
    /** Confirmed customers; for advertising only those who agreed to it. */
    String ELIGIBLE = """
            from Announcement a, User u where a.announcementId = :id
              and u.role = 'KhachHang' and u.status = true and u.emailConfirmed = true
              and (a.kind = SERVICE or exists (select 1 from MarketingConsent c
                   where c.userId = u.userId and c.withdrawnAtUtc is null))
              and (a.audience = ALL or exists (select 1 from Booking b
                   where b.user = u and b.status = 'Confirmed'))
            """;

    record NextEmail(Integer announcementId, Integer userId, String email, String fullName, boolean allowed) { }
    record StatusCount(Integer announcementId, String status, long count) { }

    @Query("select count(u) " + ELIGIBLE)
    long countEligible(@Param("id") int id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("insert into AnnouncementRecipient (announcementId, userId, status, updatedAtUtc) "
            + "select a.announcementId, u.userId, 'PENDING', :now " + ELIGIBLE)
    int enqueue(@Param("id") int id, @Param("now") Instant now);

    @Query("""
            select new com.cinema.management.repository.announcement.AnnouncementRecipientRepository$NextEmail(
                r.announcementId, r.userId, u.email, u.fullName,
                case when u.status = true and (a.kind = SERVICE or exists (select 1 from MarketingConsent c
                    where c.userId = u.userId and c.withdrawnAtUtc is null)) then true else false end)
            from AnnouncementRecipient r join Announcement a on a.announcementId = r.announcementId
              join User u on u.userId = r.userId
            where r.status = 'PENDING' and a.status = SENDING order by r.announcementId, r.userId
            """)
    List<NextEmail> findNext(Limit limit);

    /** Returns 0 when another server has taken this email or the admin has stopped the announcement meanwhile. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update AnnouncementRecipient r set r.status = 'SENDING', r.updatedAtUtc = :now
            where r.announcementId = :id and r.userId = :userId and r.status = 'PENDING'
              and exists (select 1 from Announcement a where a.announcementId = :id and a.status = SENDING)
            """)
    int claim(@Param("id") int id, @Param("userId") int userId, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update AnnouncementRecipient r set r.status = :to, r.updatedAtUtc = :now
            where r.announcementId = :id and r.userId = :userId and r.status = :from
            """)
    int change(@Param("id") int id, @Param("userId") int userId, @Param("from") String from, @Param("to") String to,
               @Param("now") Instant now);

    /** Interrupted by a restart: the email may have left, so it is not sent again. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update AnnouncementRecipient r set r.status = 'FAILED', r.updatedAtUtc = :now
            where r.status = 'SENDING' and r.updatedAtUtc < :before
            """)
    int failInterrupted(@Param("before") Instant before, @Param("now") Instant now);

    @Query("select count(r) from AnnouncementRecipient r where r.status = 'SENT' and r.updatedAtUtc >= :since")
    long countSentSince(@Param("since") Instant since);

    @Query("""
            select new com.cinema.management.repository.announcement.AnnouncementRecipientRepository$StatusCount(
                r.announcementId, r.status, count(r))
            from AnnouncementRecipient r where r.announcementId in :ids group by r.announcementId, r.status
            """)
    List<StatusCount> countByStatus(@Param("ids") Collection<Integer> ids);
}
