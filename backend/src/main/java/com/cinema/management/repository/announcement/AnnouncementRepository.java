package com.cinema.management.repository.announcement;

import com.cinema.management.model.entity.announcement.Announcement;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.*;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public interface AnnouncementRepository extends JpaRepository<Announcement, Integer> {
    List<Announcement> findAllByOrderByAnnouncementIdDesc(Limit limit);

    @Query("""
            select a from Announcement a where a.onWeb = true and a.publishedAtUtc is not null
              and (a.webUntil is null or a.webUntil >= :today)
            order by a.publishedAtUtc desc, a.announcementId desc
            """)
    List<Announcement> findOnWeb(@Param("today") LocalDate today, Limit limit);

    @Query("""
            select a.announcementId from Announcement a
            where a.status = SCHEDULED and a.sendAtUtc <= :now order by a.sendAtUtc
            """)
    List<Integer> findDueIds(@Param("now") Instant now);

    @Query("""
            select a.announcementId from Announcement a where a.status = SENDING
              and not exists (select 1 from AnnouncementRecipient r
                   where r.announcementId = a.announcementId and r.status in ('PENDING', 'SENDING'))
            """)
    List<Integer> findFinishedIds();

    /** Returns 0 when somebody else has changed the status meanwhile, for example by stopping it. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Announcement a set a.status = :to where a.announcementId = :id and a.status in :from")
    int changeStatus(@Param("id") int id, @Param("from") List<Announcement.Status> from, @Param("to") Announcement.Status to);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("""
            update Announcement a set a.status = :status, a.publishedAtUtc = :now
            where a.announcementId = :id and a.status = SCHEDULED
            """)
    int publish(@Param("id") int id, @Param("status") Announcement.Status status, @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update Announcement a set a.onWeb = false where a.announcementId = :id")
    int hide(@Param("id") int id);

    /** Advertising emails that a person could receive around this time. */
    @Query("""
            select count(a) from Announcement a where a.kind = EVENT and a.byEmail = true
              and a.status in (SCHEDULED, SENDING, DONE) and a.announcementId <> :id
              and a.sendAtUtc > :from and a.sendAtUtc < :until
            """)
    long countAdvertising(@Param("id") int id, @Param("from") Instant from, @Param("until") Instant until);
}
