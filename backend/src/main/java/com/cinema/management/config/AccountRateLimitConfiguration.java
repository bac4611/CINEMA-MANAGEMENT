package com.cinema.management.config;

import com.cinema.management.controller.account.AccountApiController;
import com.cinema.management.controller.account.AccountController;
import com.cinema.management.controller.home.HomeController;
import com.cinema.management.security.AccountRateLimiter;
import com.cinema.management.security.AccountRateLimiter.Scope;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class AccountRateLimitConfiguration implements WebMvcConfigurer {
    private final AccountRateLimiter limits;

    public AccountRateLimitConfiguration(AccountRateLimiter limits) {
        this.limits = limits;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
                if ("POST".equals(request.getMethod()) && handler instanceof HandlerMethod method
                        && (AccountController.class.isAssignableFrom(method.getBeanType())
                        || AccountApiController.class.isAssignableFrom(method.getBeanType()))) {
                    Scope scope = switch (method.getMethod().getName()) {
                        case "login" -> Scope.LOGIN_IP;
                        case "register" -> Scope.REGISTER_IP;
                        case "forgotPassword", "resendVerificationEmail", "resetPassword" -> Scope.RECOVERY_IP;
                        default -> null;
                    };
                    if (scope != null) limits.require(scope, request.getRemoteAddr());
                }
                if (handler instanceof HandlerMethod page
                        && HomeController.class.isAssignableFrom(page.getBeanType())
                        && ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()))
                        && ("index".equals(page.getMethod().getName()) || "movie".equals(page.getMethod().getName()))) {
                    limits.require(Scope.CATALOG_IP, request.getRemoteAddr());
                }
                return true;
            }
        });
    }
}
