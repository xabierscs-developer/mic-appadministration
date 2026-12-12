package com.apphub.administration.configuration;

import com.apphub.administration.adapters.in.web.AccessInterceptor;
import com.apphub.administration.adapters.in.web.SecurityHeadersFilter;
import com.apphub.administration.application.port.in.AuthUseCase;
import com.apphub.administration.application.service.AuditLog;
import java.net.URI;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Lazy;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfiguration implements WebMvcConfigurer {
    private final AccessInterceptor interceptor;

    WebConfiguration(@Lazy AuthUseCase auth, @Lazy AuditLog audit, Clock clock, @Value("${admin.origin}") String origin,
                     @Value("${admin.cookie-secure}") boolean secure) {
        validateOrigin(origin, secure);
        this.interceptor = new AccessInterceptor(auth, audit, origin, clock);
    }

    static void validateOrigin(String origin, boolean secure) {
        URI uri = URI.create(origin);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
            || (uri.getPath() != null && !uri.getPath().isEmpty())) {
            throw new IllegalArgumentException("ADMIN_ORIGIN debe ser un origen sin ruta.");
        }
        if (secure && !"https".equals(uri.getScheme())) throw new IllegalArgumentException("Configura ADMIN_ORIGIN con HTTPS.");
        if (!secure && !(Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost()) && "http".equals(uri.getScheme()))) {
            throw new IllegalArgumentException("Las cookies HTTP se permiten únicamente en desarrollo local.");
        }
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(interceptor).addPathPatterns("/api/administration/v1/**");
    }

    @Bean
    FilterRegistrationBean<SecurityHeadersFilter> securityHeaders(@Value("${admin.cookie-secure}") boolean secure) {
        FilterRegistrationBean<SecurityHeadersFilter> registration = new FilterRegistrationBean<>(new SecurityHeadersFilter(secure));
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

}
