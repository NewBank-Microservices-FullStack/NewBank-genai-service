package com.newbank.microservices.genai;

import java.io.IOException;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import tools.jackson.databind.ObjectMapper;

/**
 * #1: this service sits behind NewBank-api-gateway + NewBank-auth-service and
 * validates the JWT itself (resource server), so direct calls without a gateway
 * token are rejected. Extracts {@code roles} / {@code realm_access.roles} into
 * {@code ROLE_*} authorities so {@code @PreAuthorize} on BankTools enforces per-tool
 * roles, and applies banking security headers + RFC 7807 auth error responses.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    SecurityFilterChain filterChain(HttpSecurity http,
            JwtAuthenticationConverter jwtAuthenticationConverter,
            ObjectMapper objectMapper) throws Exception {
        return http
            .csrf(csrf -> csrf.disable())
            .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .headers(headers -> headers
                .cacheControl(Customizer.withDefaults())
                .contentTypeOptions(Customizer.withDefaults())
                .frameOptions(frame -> frame.deny())
                .referrerPolicy(ref -> ref.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                .contentSecurityPolicy(csp -> csp.policyDirectives(
                    "default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; "
                    + "img-src 'self' data:; connect-src 'self'; frame-ancestors 'none'")))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers("/", "/index.html", "/favicon.ico", "/assets/**",
                    "/actuator/health", "/actuator/health/**", "/actuator/info",
                    "/swagger-ui.html", "/swagger-ui/**", "/api-docs/**").permitAll()
                .requestMatchers("/api/v1/audit/**", "/api/v1/admin/**").hasRole("ADMIN")
                .anyRequest().authenticated())
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((req, res, authEx) ->
                    writeProblem(res, HttpStatus.UNAUTHORIZED, "Authentication required",
                        "Valid Bearer JWT is required.", objectMapper))
                .accessDeniedHandler((req, res, deniedEx) ->
                    writeProblem(res, HttpStatus.FORBIDDEN, "Forbidden",
                        "Insufficient role for this operation.", objectMapper)))
            .oauth2ResourceServer(oauth -> oauth
                .jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter)))
            .build();
    }

    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtGrantedAuthoritiesConverter scopeConverter = new JwtGrantedAuthoritiesConverter();
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Set<GrantedAuthority> authorities = new HashSet<>(scopeConverter.convert(jwt));
            extractRoles(jwt, authorities);
            return authorities;
        });
        return converter;
    }

    private static void extractRoles(Jwt jwt, Set<GrantedAuthority> authorities) {
        addRoleClaim(jwt.getClaim("roles"), authorities);
        addRoleClaim(jwt.getClaim("authorities"), authorities);
        Object realmAccess = jwt.getClaim("realm_access");
        if (realmAccess instanceof Map<?, ?> map) {
            addRoleClaim(map.get("roles"), authorities);
        }
    }

    private static void addRoleClaim(Object claim, Set<GrantedAuthority> authorities) {
        if (claim instanceof Collection<?> values) {
            for (Object val : values) {
                if (val != null) {
                    String role = String.valueOf(val).trim().toUpperCase();
                    if (!role.isEmpty()) {
                        authorities.add(new SimpleGrantedAuthority(
                            role.startsWith("ROLE_") ? role : "ROLE_" + role));
                    }
                }
            }
        }
    }

    private static void writeProblem(HttpServletResponse response, HttpStatus status,
            String title, String detail, ObjectMapper objectMapper) throws IOException {
        ProblemDetail pd = ProblemDetail.forStatus(status);
        pd.setTitle(title);
        pd.setDetail(detail);
        pd.setProperty("correlationId", CorrelationIdFilter.currentCorrelationId());
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getWriter().write(objectMapper.writeValueAsString(pd));
    }
}
