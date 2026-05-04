package com.ridewatcher.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Spring Security configuration — API key authentication for all endpoints.
 *
 * All five REST endpoints require a valid X-API-Key header.
 * Session is stateless (no cookies, no CSRF token needed).
 * Spring Security's default security headers are applied automatically:
 *   X-Frame-Options: DENY
 *   X-Content-Type-Options: nosniff
 *   X-XSS-Protection: 1; mode=block
 */
@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final AppConfig appConfig;
    private final ObjectMapper objectMapper;

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            // No CSRF needed — stateless API key auth, no session cookies
            .csrf(AbstractHttpConfigurer::disable)
            .sessionManagement(sm ->
                sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            // All endpoints require a valid API key
            .authorizeHttpRequests(auth ->
                auth.anyRequest().authenticated())
            // Register the API key filter before Spring Security's default auth filter
            .addFilterBefore(
                new ApiKeyAuthFilter(appConfig, objectMapper),
                UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
