package com.cinema.management.model.entity.announcement;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * What a customer said about advertising; no row means nothing yet. Both dates are the same for somebody who refused
 * without having agreed before. Kept apart from the account, so that signing in never depends on this table.
 */
@Entity
@Table(name = "MarketingConsents")
@Getter @Setter @NoArgsConstructor
public class MarketingConsent {
    @Id @Column(name = "UserID")
    private Integer userId;
    @Column(nullable = false)
    private Instant consentedAtUtc;
    private Instant withdrawnAtUtc;
}
