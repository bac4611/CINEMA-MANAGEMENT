package com.cinema.management.service.announcement;

import com.cinema.management.model.entity.announcement.MarketingConsent;
import com.cinema.management.repository.account.UserRepository;
import com.cinema.management.repository.announcement.MarketingConsentRepository;
import com.cinema.management.service.authentication.DefaultJwtTokenService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.crypto.Mac;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;

/** Who refused advertising by email. Everybody else with an account receives it. */
@Service
public class MarketingConsentService {
    /** Published when somebody refuses from now on. */
    public record ConsentWithdrawn(int userId, Instant at) { }

    private final MarketingConsentRepository consents;
    private final UserRepository users;
    private final AnnouncementTables tables;
    private final ApplicationEventPublisher events;
    private final String key;

    public MarketingConsentService(MarketingConsentRepository consents, UserRepository users, AnnouncementTables tables,
                                   ApplicationEventPublisher events, @Value("${security.jwt.key:}") String key) {
        this.consents = consents;
        this.users = users;
        this.tables = tables;
        this.events = events;
        this.key = key;
    }

    public boolean isAvailable() { return tables.isPresent(); }

    @Transactional(readOnly = true)
    public boolean receives(int userId) {
        return tables.isPresent() && !consents.existsByUserIdAndWithdrawnAtUtcIsNotNull(userId);
    }

    /** Returns false when nothing had to be changed. */
    @Transactional
    public boolean change(int userId, boolean agrees) {
        Instant now = Instant.now();
        boolean changed = save(userId, agrees, now);
        if (changed && !agrees) events.publishEvent(new ConsentWithdrawn(userId, now));
        return changed;
    }

    private boolean save(int userId, boolean agrees, Instant now) {
        if (!tables.isPresent()) return false;
        MarketingConsent consent = consents.findById(userId).orElse(null);
        if (consent != null && (consent.getWithdrawnAtUtc() == null) == agrees) return false;
        if (consent == null) {
            consent = new MarketingConsent();
            consent.setUserId(userId);
            consent.setConsentedAtUtc(now);
        }
        if (agrees) consent.setConsentedAtUtc(now);
        consent.setWithdrawnAtUtc(agrees ? null : now);
        consents.save(consent);
        return true;
    }

    /** For the box on the registration form. A new customer needs no email that confirms it. */
    @Transactional
    public void refuseAtRegistration(String email) {
        users.findByNormalizedEmail(email).ifPresent(user -> save(user.getUserId(), false, Instant.now()));
    }

    /** Used by the admin for refusals by phone or in reply to an email. Empty when there is no such account. */
    @Transactional
    public Optional<Boolean> withdraw(String email) {
        return users.findByNormalizedEmail(email).map(user -> change(user.getUserId(), false));
    }

    /** Lets the link in an email work without signing in. It can do nothing but refuse advertising. */
    public String token(int userId) {
        return userId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(signature(userId));
    }

    public Optional<Integer> readToken(String token) {
        int dot = token == null ? -1 : token.indexOf('.');
        if (dot < 1) return Optional.empty();
        try {
            int userId = Integer.parseInt(token.substring(0, dot));
            return MessageDigest.isEqual(Base64.getUrlDecoder().decode(token.substring(dot + 1)), signature(userId))
                    ? Optional.of(userId) : Optional.empty();
        } catch (IllegalArgumentException malformed) {
            return Optional.empty();
        }
    }

    private byte[] signature(int userId) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(DefaultJwtTokenService.getSigningKey(key));
            return mac.doFinal(("unsubscribe:" + userId).getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
