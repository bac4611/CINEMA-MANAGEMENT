package com.cinema.management.model.entity.announcement;

import jakarta.persistence.*;
import lombok.*;

import java.io.Serializable;
import java.time.Instant;

@Entity
@Table(name = "AnnouncementRecipients")
@IdClass(AnnouncementRecipient.Key.class)
@Getter @Setter @NoArgsConstructor
public class AnnouncementRecipient {
    @Id @Column(name = "AnnouncementID") private Integer announcementId;
    @Id @Column(name = "UserID") private Integer userId;
    /** PENDING, SENDING, SENT, FAILED or SKIPPED. */
    @Column(nullable = false, length = 10) private String status;
    @Column(nullable = false) private Instant updatedAtUtc;

    @Getter @Setter @NoArgsConstructor @AllArgsConstructor @EqualsAndHashCode
    public static class Key implements Serializable {
        private Integer announcementId;
        private Integer userId;
    }
}
