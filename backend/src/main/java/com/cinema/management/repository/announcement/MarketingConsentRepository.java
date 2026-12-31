package com.cinema.management.repository.announcement;

import com.cinema.management.model.entity.announcement.MarketingConsent;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MarketingConsentRepository extends JpaRepository<MarketingConsent, Integer> {
    boolean existsByUserIdAndWithdrawnAtUtcIsNull(Integer userId);
    long countByWithdrawnAtUtcIsNull();
}
