package com.cinema.management.config;

import com.cinema.management.controller.account.AccountApiController;
import com.cinema.management.controller.account.AccountController;
import com.cinema.management.controller.home.HomeController;
import com.cinema.management.security.AccountRateLimiter;
import com.cinema.management.security.AccountRateLimiter.Scope;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class AccountRateLimitConfiguration implements WebMvcConfigurer {
    private static final String DETAIL_SLOT = AccountRateLimitConfiguration.class.getName() + ".detailSlot";
    private final AccountRateLimiter limits;
    private final boolean catalogEnabled;
    private final Semaphore detailSlots;

    public AccountRateLimitConfiguration(AccountRateLimiter limits,
                                         @Value("${cinema.catalog-rate-limit.enabled:false}") boolean catalogEnabled,
                                         @Value("${cinema.catalog-rate-limit.detail-max-concurrent:8}") int maxDetailRequests) {
        if (maxDetailRequests < 1) throw new IllegalArgumentException("Movie detail concurrency must be positive");
        this.limits = limits;
        this.catalogEnabled = catalogEnabled;
        this.detailSlots = new Semaphore(maxDetailRequests);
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
                        && ("GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()))) {
                    switch (page.getMethod().getName()) {
                        case "index", "movie" -> limits.require(Scope.CATALOG_IP, request.getRemoteAddr());
                        case "details", "detailsPath" -> {
                            if (catalogEnabled) return admitMovieDetail(request, response);
                        }
                    }
                }
                return true;
            }

            @Override
            public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                        Object handler, Exception exception) {
                if (request.getAttribute(DETAIL_SLOT) != null) {
                    request.removeAttribute(DETAIL_SLOT);
                    detailSlots.release();
                }
            }

            private boolean admitMovieDetail(HttpServletRequest request, HttpServletResponse response) {
                if (!detailSlots.tryAcquire()) {
                    response.setHeader("Retry-After", "1");
                    response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
                    return false;
                }
                boolean admitted = false;
                try {
                    limits.require(Scope.MOVIE_DETAIL_IP, request.getRemoteAddr());
                    limits.require(Scope.MOVIE_DETAIL_TOTAL, "all");
                    request.setAttribute(DETAIL_SLOT, Boolean.TRUE);
                    admitted = true;
                    return true;
                } finally {
                    if (!admitted) detailSlots.release();
                }
            }
        });
    }
}
