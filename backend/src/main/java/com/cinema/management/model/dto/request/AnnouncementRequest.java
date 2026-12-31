package com.cinema.management.model.dto.request;

import com.cinema.management.model.entity.announcement.Announcement;
import lombok.*;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;
import java.time.LocalDateTime;

/** The admin's form. Dates and times are Vietnamese. */
@Getter @Setter @NoArgsConstructor
public class AnnouncementRequest {
    private Integer id;
    private Announcement.Kind kind = Announcement.Kind.EVENT;
    private String title = "";
    private String body = "";
    private String imageUrl = "";
    /** Empty, "schedule" or the id of a movie. */
    private String link = "";
    private boolean onWeb = true;
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
    private LocalDate webUntil;
    private boolean byEmail;
    /** All customers or, unless the admin says so, only those below. */
    private Announcement.Audience audience = Announcement.Audience.SELECTED;
    /** Account numbers with commas in between: one field, because servers limit the number of fields. */
    private String recipientIds = "";
    /** Empty means at once. */
    @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
    private LocalDateTime sendAt;
}
