package com.cinema.management.controller.account;

import com.cinema.management.service.account.AccountService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest(properties = {
        "cinema.turnstile.enabled=true",
        "cinema.turnstile.site-key=test-public-site-key",
        "cinema.turnstile.secret-key=test-private-secret-key"
})
class AccountTurnstileIntegrationTests {
    @Autowired private WebApplicationContext context;
    @MockitoBean private AccountService accounts;

    @Test
    void enabledTurnstileRendersPublicKeyAndRejectsMissingTokens() throws Exception {
        var mvc = webAppContextSetup(context).apply(springSecurity()).build();
        mvc.perform(get("/account/login"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("data-sitekey=\"test-public-site-key\"")))
                .andExpect(content().string(not(containsString("test-private-secret-key"))));
        mvc.perform(post("/account/login").with(csrf())
                        .param("email", "a@example.com").param("password", "example-password"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Vui lòng hoàn thành xác minh bảo mật")));
        mvc.perform(post("/api/account/login").contentType("application/json")
                        .content("""
                                {"email":"a@example.com","password":"example-password"}
                                """))
                .andExpect(status().isBadRequest());
        verify(accounts, never()).authenticate(any(), anyBoolean());
    }
}
