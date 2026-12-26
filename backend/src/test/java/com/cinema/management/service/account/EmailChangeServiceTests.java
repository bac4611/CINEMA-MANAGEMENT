package com.cinema.management.service.account;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.repository.account.UserRepository;
import com.cinema.management.security.AccountRateLimiter;
import com.cinema.management.service.email.EmailSender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class EmailChangeServiceTests {
    private static final String OLD = "old@example.com";
    private static final String NEW = "new@example.com";
    private final UserRepository users = mock(UserRepository.class);
    private final EmailSender sender = mock(EmailSender.class);
    private final AccountRateLimiter limits = mock(AccountRateLimiter.class);

    @Test
    void requestKeepsCurrentEmailAndStoresOnlyTheTokenHashWithAnExpiry() {
        var redis = mock(StringRedisTemplate.class);
        @SuppressWarnings("unchecked")
        var values = (ValueOperations<String, String>) mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        var user = setUpUser();
        var service = service(redis, "test:");

        assertTrue(service.request(42, "New@Example.com"));
        assertEquals(OLD, user.getEmail());
        verify(users, never()).saveAndFlush(any());
        String token = sentToken();
        var stored = ArgumentCaptor.forClass(String.class);
        verify(values).set(eq("test:email-change:42"), stored.capture(), eq(Duration.ofMinutes(30)));
        assertTrue(stored.getValue().matches("[0-9a-f]{64}:new@example\\.com"));
        assertFalse(stored.getValue().contains(token));

        when(redis.execute(any(RedisScript.class), eq(List.of("test:email-change:42")), anyString()))
                .thenReturn(NEW).thenReturn(null);
        assertTrue(service.confirm(42, token));
        assertEquals(NEW, user.getEmail());
        assertNull(user.getPasswordResetTokenHash());
        assertFalse(service.confirm(42, token));
        verify(users).saveAndFlush(user);
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "REDIS_TEST_PORT", matches = "[0-9]+")
    void redisRejectsWrongAndSupersededTokensAndConsumesTheCurrentTokenOnce() {
        var factory = new LettuceConnectionFactory("127.0.0.1",
                Integer.parseInt(System.getenv("REDIS_TEST_PORT")));
        factory.afterPropertiesSet();
        try {
            var redis = new StringRedisTemplate(factory);
            String prefix = "test:" + UUID.randomUUID() + ":";
            var user = setUpUser();
            var service = service(redis, prefix);

            assertTrue(service.request(42, NEW));
            String oldToken = sentToken();
            clearInvocations(sender);
            assertTrue(service.request(42, NEW));
            String token = sentToken();
            assertFalse(service.confirm(42, oldToken));
            assertEquals(OLD, user.getEmail());
            long ttl = redis.getExpire(prefix + "email-change:42");
            assertTrue(ttl > 0 && ttl <= 1800);
            assertTrue(service.confirm(42, token));
            assertFalse(service.confirm(42, token));
            assertEquals(NEW, user.getEmail());
            assertFalse(redis.hasKey(prefix + "email-change:42"));
            verify(users).saveAndFlush(user);
        } finally {
            factory.destroy();
        }
    }

    private User setUpUser() {
        var user = new User();
        user.setUserId(42);
        user.setStatus(true);
        user.setEmailConfirmed(true);
        user.setEmail(OLD);
        user.setPasswordResetTokenHash("old-recovery-token");
        when(users.findById(42)).thenReturn(Optional.of(user));
        when(users.findForUpdate(42)).thenReturn(Optional.of(user));
        when(sender.sendHtmlEmail(eq(NEW), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(null));
        return user;
    }

    private EmailChangeService service(StringRedisTemplate redis, String prefix) {
        return new EmailChangeService(users, redis, sender, limits, prefix, "https://cinema.example");
    }

    private String sentToken() {
        var body = ArgumentCaptor.forClass(String.class);
        verify(sender).sendHtmlEmail(eq(NEW), anyString(), body.capture());
        var match = Pattern.compile("https://cinema\\.example/account/confirm-email-change\\?token=([A-Za-z0-9_-]{43})")
                .matcher(body.getValue());
        assertTrue(match.find());
        return match.group(1);
    }
}