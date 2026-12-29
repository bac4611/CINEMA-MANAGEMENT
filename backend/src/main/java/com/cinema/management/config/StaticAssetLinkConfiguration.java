package com.cinema.management.config;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.resource.ResourceUrlEncodingFilter;

import java.io.IOException;

/**
 * Replaces Spring Boot's filter, which searches the static resources for every link in a page.
 * Misses are never cached, so page links such as /movies/details cost a jar search on each render.
 */
@Configuration(proxyBeanMethods = false)
public class StaticAssetLinkConfiguration {
    @Bean
    @ConditionalOnProperty("spring.web.resources.chain.enabled")
    FilterRegistrationBean<ResourceUrlEncodingFilter> resourceUrlEncodingFilter() {
        var registration = new FilterRegistrationBean<ResourceUrlEncodingFilter>(new VersionedAssetFilter());
        registration.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR);
        return registration;
    }

    /** Only looks up the paths in spring.web.resources.chain.strategy.content.paths. */
    static final class VersionedAssetFilter extends ResourceUrlEncodingFilter {
        @Override
        public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            var original = (HttpServletResponse) response;
            String root = ((HttpServletRequest) request).getContextPath();
            super.doFilter(request, response, (nextRequest, versioning) -> chain.doFilter(nextRequest,
                    new HttpServletResponseWrapper((HttpServletResponse) versioning) {
                        @Override
                        public String encodeURL(String url) {
                            boolean versioned = url.startsWith(root + "/css/") || url.startsWith(root + "/js/");
                            return versioned ? super.encodeURL(url) : original.encodeURL(url);
                        }
                    }));
        }
    }
}
