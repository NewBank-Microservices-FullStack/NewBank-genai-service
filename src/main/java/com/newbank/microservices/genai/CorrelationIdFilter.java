package com.newbank.microservices.genai;

import java.io.IOException;
import java.util.UUID;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Propagates or assigns an {@code X-Correlation-ID} across incoming HTTP requests,
 * MDC log context, HTTP responses, and downstream microservice calls.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class CorrelationIdFilter extends OncePerRequestFilter {

    public static final String HEADER_CORRELATION_ID = "X-Correlation-ID";
    public static final String HEADER_REQUEST_ID = "X-Request-ID";
    public static final String MDC_CORRELATION_ID = "correlationId";
    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9._-]{1,64}$");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String correlationId = resolveCorrelationId(request);
        MDC.put(MDC_CORRELATION_ID, correlationId);
        response.setHeader(HEADER_CORRELATION_ID, correlationId);
        try {
            filterChain.doFilter(request, response);
        }
        finally {
            MDC.remove(MDC_CORRELATION_ID);
        }
    }

    static String resolveCorrelationId(HttpServletRequest request) {
        String candidate = request.getHeader(HEADER_CORRELATION_ID);
        if (candidate == null || candidate.isBlank()) {
            candidate = request.getHeader(HEADER_REQUEST_ID);
        }
        if (candidate != null && SAFE_ID.matcher(candidate.trim()).matches()) {
            return candidate.trim();
        }
        return UUID.randomUUID().toString();
    }

    public static String currentCorrelationId() {
        String id = MDC.get(MDC_CORRELATION_ID);
        return (id == null || id.isBlank()) ? "none" : id;
    }
}
