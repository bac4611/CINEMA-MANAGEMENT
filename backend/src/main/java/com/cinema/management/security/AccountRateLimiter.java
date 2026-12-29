package com.cinema.management.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

@Component
public class AccountRateLimiter {
    public enum Scope {
        LOGIN_IP(60), REGISTER_IP(60), RECOVERY_IP(60),
        LOGIN_ACCOUNT(60), EMAIL_RECIPIENT(600), EMAIL_TOTAL(60), CATALOG_IP(60), EMAIL_CHANGE_ACCOUNT(600),
        MOVIE_DETAIL_IP(60), MOVIE_DETAIL_TOTAL(1);

        final int seconds;

        Scope(int seconds) {
            this.seconds = seconds;
        }
    }

    private static final DefaultRedisScript<Long> RESERVE = new DefaultRedisScript<>("""
            local count = tonumber(redis.call('GET', KEYS[1]) or '0')
            if count >= tonumber(ARGV[1]) then
                return math.max(1, redis.call('TTL', KEYS[1]))
            end
            if count == 0 then
                redis.call('SET', KEYS[1], 1, 'EX', ARGV[2])
            else
                redis.call('INCR', KEYS[1])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final boolean enabled;
    private final boolean catalogEnabled;
    private final String prefix;
    private final int[] limits;

    public AccountRateLimiter(StringRedisTemplate redis,
                              @Value("${cinema.account-rate-limit.enabled:false}") boolean enabled,
                              @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix,
                              @Value("${cinema.account-rate-limit.login-ip:30}") int loginIp,
                              @Value("${cinema.account-rate-limit.register-ip:8}") int registerIp,
                              @Value("${cinema.account-rate-limit.recovery-ip:10}") int recoveryIp,
                              @Value("${cinema.account-rate-limit.login-account:10}") int loginAccount,
                              @Value("${cinema.account-rate-limit.email-recipient:4}") int emailRecipient,
                              @Value("${cinema.account-rate-limit.email-total:60}") int emailTotal,
                              @Value("${cinema.catalog-rate-limit.enabled:false}") boolean catalogEnabled,
                              @Value("${cinema.catalog-rate-limit.requests-per-minute:120}") int catalogIp,
                              @Value("${cinema.catalog-rate-limit.detail-ip-per-minute:30}") int detailIp,
                              @Value("${cinema.catalog-rate-limit.detail-total-per-second:20}") int detailTotal) {
        this.redis = redis;
        this.enabled = enabled;
        this.catalogEnabled = catalogEnabled;
        this.prefix = prefix + "account-rate-limit:";
        this.limits = new int[]{loginIp, registerIp, recoveryIp, loginAccount, emailRecipient, emailTotal, catalogIp, 4,
                detailIp, detailTotal};
        for (int limit : limits) {
            if (limit < 1) throw new IllegalArgumentException("Account rate limits must be positive");
        }
    }

    public void require(Scope scope, String identity) {
        boolean active = switch (scope) {
            case CATALOG_IP, MOVIE_DETAIL_IP, MOVIE_DETAIL_TOTAL -> catalogEnabled;
            default -> enabled;
        };
        if (!active) return;
        String key = prefix + scope.name() + ":" + digest(identity);
        Long retry;
        try {
            retry = redis.execute(RESERVE, List.of(key), Integer.toString(limits[scope.ordinal()]),
                    Integer.toString(scope.seconds));
        } catch (DataAccessException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Rate limiting is temporarily unavailable", exception);
        }
        if (retry == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Rate limiting is temporarily unavailable");
        }
        if (retry > 0) throw new RateLimitExceeded(retry);
    }

    private static String digest(String identity) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(identity.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static final class RateLimitExceeded extends ResponseStatusException {
        private final HttpHeaders headers = new HttpHeaders();

        RateLimitExceeded(long retrySeconds) {
            super(HttpStatus.TOO_MANY_REQUESTS, "Too many requests. Please try again later.");
            headers.set(HttpHeaders.RETRY_AFTER, Long.toString(retrySeconds));
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }
    }
}
