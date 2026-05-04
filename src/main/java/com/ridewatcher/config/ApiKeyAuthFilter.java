package com.ridewatcher.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * Validates the X-API-Key header on every request.
 *
 * IMPORTANT: This class must NOT be annotated with @Component.
 * Spring Boot would auto-register it as a servlet filter AND SecurityConfig
 * registers it explicitly — causing double execution on every request.
 * It is instantiated manually in SecurityConfig.
 *
 * Fail-secure: if API_KEY env var is not configured on the server,
 * all requests are rejected with 401.
 */
@Slf4j
@RequiredArgsConstructor
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    static final String API_KEY_HEADER = "X-API-Key";

    private final AppConfig appConfig;
    private final ObjectMapper objectMapper;

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain chain)
            throws ServletException, IOException {

        String expectedKey = appConfig.getApiKey();

        // Fail-secure: reject all requests when no server key is configured
        if (expectedKey == null || expectedKey.isBlank()) {
            log.warn("[SECURITY] API_KEY not configured — rejecting request from {}",
                request.getRemoteAddr());
            sendUnauthorized(response, "Service not configured — contact administrator");
            return;
        }

        String providedKey = request.getHeader(API_KEY_HEADER);

        if (expectedKey.equals(providedKey)) {
            var auth = new UsernamePasswordAuthenticationToken(
                "api-client", null,
                List.of(new SimpleGrantedAuthority("ROLE_API")));
            SecurityContextHolder.getContext().setAuthentication(auth);
            chain.doFilter(request, response);
        } else {
            log.warn("[SECURITY] Invalid or missing {} header from {}",
                API_KEY_HEADER, request.getRemoteAddr());
            sendUnauthorized(response, "Unauthorized");
        }
    }

    private void sendUnauthorized(HttpServletResponse response, String message)
            throws IOException {
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write(
            objectMapper.writeValueAsString(Map.of("error", message)));
    }
}
