package com.cinema.management.repository.announcement;

import com.cinema.management.model.entity.announcement.AnnouncementRecipient;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface AnnouncementRecipientRepository extends JpaRepository<AnnouncementRecipient, AnnouncementRecipient.Key> {
    /** Customers whose account is not blocked; advertising leaves out those who refused it. */
    String ELIGIBLE = """
            from Announcement a, User u where a.announcementId = :id
              and u.role = 'KhachHang' and u.status = true
              and (a.kind = SERVICE or not exists (select 1 from MarketingConsent c
                   where c.userId = u.userId and c.withdrawnAtUtc is not null))
              and (a.audience = ALL
                   or a.audience = BUYERS and exists (select 1 from Booking b where b.user = u and b.status = 'Confirmed')
                   or a.audience = SELECTED and exists (select 1 from AnnouncementRecipient r
                        where r.announcementId = a.announcementId and r.userId = u.userId))
            """;

    record NextEmail(Integer announcementId, Integer userId, String email, String fullName, boolean allowed) { }
    /** One line of the list in which the admin chooses the recipients. */
    record Account(Integer id, String name, String email, boolean active, boolean confirmed,
                   boolean refused, boolean buyer, boolean google) { }
    record StatusCount(Integer announcementId, String status, long count) { }

    @Query("select count(u) " + ELIGIBLE)
    long countEligible(@Param("id") int id);

    @Query("select count(u) " + ELIGIBLE + " and u.emailConfirmed = false")
    long countUnconfirmed(@Param("id") int id);

    /** Recipients who already have as many advertising emails since then as the law allows for one day. */
    @Query("select count(u) " + ELIGIBLE + """
              and (select count(r) from AnnouncementRecipient r join Announcement x on x.announcementId = r.announcementId
                   where r.userId = u.userId and x.kind = EVENT and x.announcementId <> :id
                     and x.status in (SENDING, DONE) and r.status in ('PENDING', 'SENDING', 'SENT')
                     and r.updatedAtUtc >= :since) >= :allowed
            """)
    long countSaturated(@Param("id") int id, @Param("since") Instant since, @Param("allowed") long allowed);

    @Query("select u.userId " + ELIGIBLE)
    List<Integer> findEligibleIds(@Param("id") int id);

    @Query("select r.userId from AnnouncementRecipient r where r.announcementId = :id")
    List<Integer> findUserIds(@Param("id") int id);

    @Query("""
            select new com.cinema.management.repository.announcement.AnnouncementRecipientRepository$Account(
                u.userId, u.fullName, u.email, u.status, u.emailConfirmed,
                case when exists (select 1 from MarketingConsent c
                    where c.userId = u.userId and c.withdrawnAtUtc is not null) then true else false end,
                case when exists (select 1 from Booking b
                    where b.user = u and b.status = 'Confirmed') then true else false end,
                case when lower(u.externalProvider) = 'google' then true else false end)
            from User u where u.role = 'KhachHang' order by u.fullName, u.userId
            """)
    List<Account> findCustomers();

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from AnnouncementRecipient r where r.announcementId = :id")
    int clear(@Param("id") int id);

    /** For a draft; nothing is sent before the announcement itself is. Numbers that are not customers are left out. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("insert into AnnouncementRecipient (announcementId, userId, status, updatedAtUtc) "
            + "select a.announcementId, u.userId, 'PENDING', :now from Announcement a, User u "
            + "where a.announcementId = :id and u.role = 'KhachHang' and u.userId in :userIds")
    int select(@Param("id") int id, @Param("userIds") Collection<Integer> userIds, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("insert into AnnouncementRecipient (announcementId, userId, status, updatedAtUtc) "
            + "select a.announcementId, u.userId, 'PENDING', :now " + ELIGIBLE)
    int enqueue(@Param("id") int id, @Param("now") Instant now);

    @Query("""
            select new com.cinema.management.repository.announcement.AnnouncementRecipientRepository$NextEmail(
                r.announcementId, r.userId, u.email, u.fullName,
                case when u.status = true and (a.kind = SERVICE or not exists (select 1 from MarketingConsent c
                    where c.userId = u.userId and c.withdrawnAtUtc is not null)) then true else false end)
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
