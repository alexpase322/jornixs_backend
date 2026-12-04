package com.apv.chronotrack.platform;

import com.apv.chronotrack.config.JwtAuthenticationFilter;
import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.utils.JsonError;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;

/**
 * The platform panel's own security chain: own sessions, closed by default. Company tokens mean
 * nothing here, and platform sessions mean nothing in the other chain.
 */
@Configuration
public class PlatformSecurityConfig {

    static final String OWNER = "PLATFORM_OWNER";

    /** The only paths that work without a session. All POST. */
    static final String[] PUBLIC = {
            "/api/platform/auth/login",
            "/api/platform/auth/totp/setup",
            "/api/platform/auth/totp/verify",
            "/api/platform/auth/password/request",
            "/api/platform/auth/password/reset"
    };

    @Bean
    @Order(1)
    public SecurityFilterChain platformSecurityFilterChain(HttpSecurity http, PlatformSessionService sessionService) throws Exception {
        http
                .securityMatcher("/api/platform/**")
                .csrf(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults()) // the same origins, methods and headers as the rest
                .headers(headers -> headers
                        .cacheControl(HeadersConfigurer.CacheControlConfig::disable)
                        .addHeaderWriter(new StaticHeadersWriter(HttpHeaders.CACHE_CONTROL, "no-store")))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, PUBLIC).permitAll()
                        .anyRequest().hasAuthority(OWNER))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, refused) -> JsonError.write(response, signIn()))
                        .accessDeniedHandler((request, response, refused) -> JsonError.write(response, signIn())))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .addFilterBefore(new PlatformSessionFilter(sessionService), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }

    /** The JWT filter is a bean, which would also run it outside its security chain: here too. */
    @Bean
    public FilterRegistrationBean<JwtAuthenticationFilter> jwtFilterOnlyInItsChain(JwtAuthenticationFilter filter) {
        FilterRegistrationBean<JwtAuthenticationFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    private static ApiException signIn() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "PLATFORM_SIGN_IN", "Sign in to the platform panel.");
    }
}
