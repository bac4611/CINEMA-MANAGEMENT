package com.cinema.management.service.account;

import com.cinema.management.repository.account.UserRepository;
import com.cinema.management.security.AccountRateLimiter;
import com.cinema.management.security.AccountRateLimiter.Scope;
import com.cinema.management.service.email.EmailSender;
import com.cinema.management.service.email.EmailTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

@Service
public class EmailChangeService {
    private static final Duration TTL = Duration.ofMinutes(30);
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final DefaultRedisScript<String> CONSUME = new DefaultRedisScript<>("""
            local pending = redis.call('GET', KEYS[1])
            if not pending or string.sub(pending, 1, string.len(ARGV[1])) ~= ARGV[1] then
                return nil
            end
            redis.call('DEL', KEYS[1])
            return string.sub(pending, string.len(ARGV[1]) + 1)
            """, String.class);

    private final UserRepository users;
    private final StringRedisTemplate redis;
    private final EmailSender sender;
    private final AccountRateLimiter limits;
    private final String prefix;
    private final String publicUrl;

    public EmailChangeService(UserRepository users, StringRedisTemplate redis, EmailSender sender,
                              AccountRateLimiter limits,
                              @Value("${cinema.cache.redis-prefix:cinema:local:v1:}") String prefix,
                              @Value("${cinema.public-base-url:http://localhost:8080}") String publicUrl) {
        this.users = users;
        this.redis = redis;
        this.sender = sender;
        this.limits = limits;
        this.prefix = prefix + "email-change:";
        this.publicUrl = publicUrl;
    }

    public boolean request(int userId, String requestedEmail) {
        String newEmail = normalize(requestedEmail);
        var user = users.findById(userId).orElse(null);
        if (user == null || !user.isStatus() || !user.isEmailConfirmed()
                || users.findByNormalizedEmail(newEmail).isPresent()) {
            return false;
        }

        limits.require(Scope.EMAIL_CHANGE_ACCOUNT, Integer.toString(userId));
        limits.require(Scope.EMAIL_RECIPIENT, newEmail);
        limits.require(Scope.EMAIL_TOTAL, "all");
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String link = UriComponentsBuilder.fromUriString(publicUrl)
                .pathSegment("account", "confirm-email-change").queryParam("token", token)
                .build().encode().toUriString();
        // The old address binds the request to the current account state. Only the token hash is stored.
        redis.opsForValue().set(prefix + userId, proof(token, user.getEmail()) + newEmail, TTL);
        sender.sendHtmlEmail(newEmail, "Xác nhận đổi email COSMOS Cinema",
                EmailTemplate.action("Xác nhận email mới", user.getFullName(),
                        "Hãy đăng nhập đúng tài khoản COSMOS của bạn, sau đó bấm nút bên dưới để xác nhận địa chỉ email mới.",
                        "Xác nhận email mới", link, "Liên kết có hiệu lực trong 30 phút.",
                        "Nếu bạn không yêu cầu đổi email, hãy bỏ qua thư này.")).join();
        return true;
    }

    @Transactional
    public boolean confirm(int userId, String token) {
        if (!TOKEN.matcher(token).matches()) return false;
        var user = users.findForUpdate(userId).orElse(null);
        if (user == null || !user.isStatus() || !user.isEmailConfirmed()) return false;

        String newEmail = redis.execute(CONSUME, List.of(prefix + userId), proof(token, user.getEmail()));
        if (newEmail == null || users.findByNormalizedEmail(newEmail).isPresent()) return false;

        user.setEmail(newEmail);
        user.setEmailVerificationTokenHash(null);
        user.setEmailVerificationTokenExpiresAt(null);
        user.setPasswordResetTokenHash(null);
        user.setPasswordResetTokenExpiresAt(null);
        user.setPasswordResetLastSentAt(null);
        users.saveAndFlush(user);
        return true;
    }

    private static String proof(String token, String oldEmail) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((token + ":" + normalize(oldEmail)).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest) + ":";
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }
}