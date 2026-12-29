package com.cinema.management.controller.account;

import com.cinema.management.security.AccountRateLimiter;
import com.cinema.management.security.AccountRateLimiter.Scope;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;

import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest(properties = {
        "cinema.account-rate-limit.enabled=true",
        "cinema.catalog-rate-limit.enabled=true"
})
class AccountRateLimitIntegrationTests {
    @Autowired private WebApplicationContext context;
    @Autowired private AccountRateLimiter limits;
    @MockitoBean private StringRedisTemplate redis;

    @Test
    void allLoginAliasesShareAnIpBudgetAndReturnRetryAfter() throws Exception {
        when(redis.execute(any(RedisScript.class), anyList(), eq("30"), eq("60"))).thenReturn(15L);
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();

        for (String route : new String[]{"/account/login", "/Account/Login", "/api/account/login", "/login"}) {
            mvc.perform(post(route).with(csrf()))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(header().string("Retry-After", "15"));
        }

        verify(redis, times(4)).execute(any(RedisScript.class),
                argThat(keys -> keys.size() == 1 && keys.getFirst().contains("LOGIN_IP:")),
                eq("30"), eq("60"));
    }

    @Test
    void publicCatalogPagesShareAnIpBudgetAndReturnRetryAfter() throws Exception {
        when(redis.execute(any(RedisScript.class), anyList(), eq("120"), eq("60"))).thenReturn(17L);
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();

        mvc.perform(get("/home")).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "17"));
        mvc.perform(get("/movies")).andExpect(status().isTooManyRequests());
        mvc.perform(head("/movies")).andExpect(status().isTooManyRequests());

        var keys = org.mockito.ArgumentCaptor.<java.util.List<String>>captor();
        verify(redis, times(3)).execute(any(RedisScript.class), keys.capture(), eq("120"), eq("60"));
        assertEquals(1, keys.getAllValues().stream().distinct().count());
        org.junit.jupiter.api.Assertions.assertTrue(keys.getValue().getFirst().contains("CATALOG_IP:"));
    }

    @Test
    void movieDetailRoutesShareAGlobalBudgetAcrossClientAddresses() throws Exception {
        when(redis.execute(any(RedisScript.class), anyList(), eq("30"), eq("60"))).thenReturn(0L);
        when(redis.execute(any(RedisScript.class), anyList(), eq("20"), eq("1"))).thenReturn(1L);
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();

        mvc.perform(get("/movies/details").param("id", "1")
                .with(request -> { request.setRemoteAddr("192.0.2.1"); return request; }))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "1"));
        mvc.perform(head("/movies/details/2")
                .with(request -> { request.setRemoteAddr("192.0.2.2"); return request; }))
                .andExpect(status().isTooManyRequests());

        var ipKeys = org.mockito.ArgumentCaptor.<java.util.List<String>>captor();
        verify(redis, times(2)).execute(any(RedisScript.class), ipKeys.capture(), eq("30"), eq("60"));
        assertEquals(2, ipKeys.getAllValues().stream().distinct().count());

        var totalKeys = org.mockito.ArgumentCaptor.<java.util.List<String>>captor();
        verify(redis, times(2)).execute(any(RedisScript.class), totalKeys.capture(), eq("20"), eq("1"));
        assertEquals(1, totalKeys.getAllValues().stream().distinct().count());
    }

    @Test
    void redisFailureRejectsProtectedRequests() throws Exception {
        when(redis.execute(any(RedisScript.class), anyList(), eq("8"), eq("60")))
                .thenThrow(new RedisConnectionFailureException("unavailable"));
        webAppContextSetup(context).apply(springSecurity()).build()
                .perform(post("/api/account/register"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void recipientBudgetReportsRetryAfter() {
        when(redis.execute(any(RedisScript.class), anyList(), eq("4"), eq("600"))).thenReturn(25L);
        var failure = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> limits.require(Scope.EMAIL_RECIPIENT, "person@example.com"));
        assertEquals(429, failure.getStatusCode().value());
        assertEquals("25", failure.getHeaders().getFirst("Retry-After"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "REDIS_TEST_PORT", matches = "[0-9]+")
    void redisAtomicallyEnforcesTheBudgetAndStoresAnExpiry() {
        var factory = new LettuceConnectionFactory("127.0.0.1",
                Integer.parseInt(System.getenv("REDIS_TEST_PORT")));
        factory.afterPropertiesSet();
        try {
            var template = new StringRedisTemplate(factory);
            var limiter = new AccountRateLimiter(template, true, "test:" + UUID.randomUUID() + ":",
                    2, 2, 2, 2, 2, 2, true, 2, 2, 2);
            limiter.require(Scope.EMAIL_RECIPIENT, "person@example.com");
            limiter.require(Scope.EMAIL_RECIPIENT, "person@example.com");

            var failure = assertThrows(org.springframework.web.server.ResponseStatusException.class,
                    () -> limiter.require(Scope.EMAIL_RECIPIENT, "person@example.com"));
            assertEquals(429, failure.getStatusCode().value());
            long retry = Long.parseLong(failure.getHeaders().getFirst("Retry-After"));
            org.junit.jupiter.api.Assertions.assertTrue(retry > 0 && retry <= 600);
            limiter.require(Scope.EMAIL_RECIPIENT, "another@example.com");
        } finally {
            factory.destroy();
        }
    }
}
