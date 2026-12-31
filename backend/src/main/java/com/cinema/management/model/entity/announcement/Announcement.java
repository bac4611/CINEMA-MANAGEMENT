package com.cinema.management.model.entity.announcement;

import com.cinema.management.model.entity.account.User;
import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;
import java.time.LocalDate;

/** Something the admin tells customers, on the website, by email or both. */
@Entity
@Table(name = "Announcements")
@Getter @Setter @NoArgsConstructor
public class Announcement {
    /** An event is advertising: its emails are labelled and never go to people who refused them. */
    public enum Kind { EVENT, SERVICE }
    /** SELECTED: the recipients are saved together with the draft. BUYERS is no longer offered but can still be read. */
    public enum Audience { ALL, BUYERS, SELECTED }
    public enum Status { DRAFT, SCHEDULED, SENDING, DONE, STOPPED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "AnnouncementID")
    private Integer announcementId;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 10)
    private Kind kind = Kind.EVENT;
    @Column(nullable = false, length = 100)
    private String title = "";
    @Column(nullable = false, length = 4000)
    private String body = "";
    @Column(length = 500)
    private String imageUrl;
    /** A page of this website, never another one. */
    @Column(length = 200)
    private String linkPath;
    @Column(nullable = false)
    private boolean onWeb;
    /** The last day in Vietnam on which the website shows it. */
    private LocalDate webUntil;
    @Column(nullable = false)
    private boolean byEmail;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 10)
    private Audience audience = Audience.ALL;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 10)
    private Status status = Status.DRAFT;
    private Instant sendAtUtc;
    private Instant publishedAtUtc;
    @Column(nullable = false)
    private Instant createdAtUtc;
    @ManyToOne(fetch = FetchType.LAZY) @JoinColumn(name = "CreatedByUserID", nullable = false)
    private User createdBy;

    public String getLinkLabel() {
        return linkPath == null ? null : linkPath.startsWith("/movies/") ? "Xem phim" : "Xem lịch chiếu";
    }
}
