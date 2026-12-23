package com.cinema.management.service.authentication;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.time.Duration;

@Component
public class AccountTurnstile {
    public static final String ERROR_MESSAGE = "Vui lòng hoàn thành xác minh bảo mật rồi thử lại.";
    private final boolean enabled;
    private final String siteKey;
    private final String secretKey;
    private final RestClient client;

    public AccountTurnstile(@Value("${cinema.turnstile.enabled:false}") boolean enabled,
                            @Value("${cinema.turnstile.site-key:}") String siteKey,
                            @Value("${cinema.turnstile.secret-key:}") String secretKey) {
        if (enabled && (siteKey.isBlank() || secretKey.isBlank())) {
            throw new IllegalStateException("Turnstile requires both the site key and the secret key");
        }
        this.enabled = enabled;
        this.siteKey = siteKey;
        this.secretKey = secretKey;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(3));
        this.client = RestClient.builder().requestFactory(factory)
                .baseUrl("https://challenges.cloudflare.com").build();
    }

    public String siteKey() {
        return enabled ? siteKey : "";
    }

    public boolean verify(String token) {
        if (!enabled) return true;
        if (token == null || token.isBlank() || token.length() > 2048) return false;

        var form = new LinkedMultiValueMap<String, String>();
        form.add("secret", secretKey);
        form.add("response", token);
        try {
            var response = client.post().uri("/turnstile/v0/siteverify")
                    .contentType(org.springframework.http.MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form).retrieve().body(Verification.class);
            return response != null && response.success();
        } catch (RestClientException exception) {
            return false;
        }
    }

    private record Verification(boolean success) {}
}
