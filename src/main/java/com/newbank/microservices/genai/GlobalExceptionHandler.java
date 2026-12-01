package com.newbank.microservices.genai;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.client.RestClientResponseException;

/**
 * #11: RFC 7807 problem details for every failure mode. Validation, auth,
 * rate-limit, budget, guardrail, circuit-breaker, and downstream errors map to
 * sanitized HTTP statuses with correlationId — never leaking stack traces or PII.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger LOG = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ProblemDetail validation(MethodArgumentNotValidException ex) {
        String detail = ex.getBindingResult().getFieldErrors().stream()
            .map(f -> f.getField() + ": " + f.getDefaultMessage())
            .reduce((a, b) -> a + "; " + b).orElse("invalid request");
        return problem(HttpStatus.BAD_REQUEST, "Validation failed", detail);
    }

    @ExceptionHandler(ConstraintViolationException.class)
    ProblemDetail constraintViolation(ConstraintViolationException ex) {
        String detail = ex.getConstraintViolations().stream()
            .map(v -> v.getPropertyPath() + ": " + v.getMessage())
            .reduce((a, b) -> a + "; " + b).orElse("invalid parameters");
        return problem(HttpStatus.BAD_REQUEST, "Constraint violation", detail);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ProblemDetail unreadable(HttpMessageNotReadableException ex) {
        return problem(HttpStatus.BAD_REQUEST, "Malformed request", "Invalid JSON request body.");
    }

    @ExceptionHandler(NewBankChatClient.RateLimitedException.class)
    ProblemDetail rateLimited(NewBankChatClient.RateLimitedException ex) {
        return problem(HttpStatus.TOO_MANY_REQUESTS, "Rate limit exceeded", ex.getMessage());
    }

    @ExceptionHandler(Guardrails.TokenBudgetExceededException.class)
    ProblemDetail tokenBudget(Guardrails.TokenBudgetExceededException ex) {
        return problem(HttpStatus.TOO_MANY_REQUESTS, "Token budget exceeded", ex.getMessage());
    }

    @ExceptionHandler(Guardrails.GuardrailException.class)
    ProblemDetail guardrail(Guardrails.GuardrailException ex) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT, "Blocked by policy", ex.getMessage());
    }

    @ExceptionHandler(BankTools.ConfirmationRequiredException.class)
    ProblemDetail confirmation(BankTools.ConfirmationRequiredException ex) {
        return problem(HttpStatus.CONFLICT, "Confirmation required", ex.getMessage());
    }

    @ExceptionHandler(CallNotPermittedException.class)
    ProblemDetail circuitOpen(CallNotPermittedException ex) {
        return problem(HttpStatus.SERVICE_UNAVAILABLE, "Service temporarily unavailable",
            "Downstream banking circuit breaker is open. Please retry shortly.");
    }

    @ExceptionHandler(AIDataProvider.DownstreamUnavailableException.class)
    ProblemDetail downstream(AIDataProvider.DownstreamUnavailableException ex) {
        return problem(HttpStatus.BAD_GATEWAY, "Downstream service unavailable", ex.getMessage());
    }

    @ExceptionHandler(RestClientResponseException.class)
    ProblemDetail downstreamHttp(RestClientResponseException ex) {
        return problem(HttpStatus.BAD_GATEWAY, "Downstream error",
            "Downstream banking service returned HTTP " + ex.getStatusCode().value());
    }

    @ExceptionHandler(AccessDeniedException.class)
    ProblemDetail denied(AccessDeniedException ex) {
        return problem(HttpStatus.FORBIDDEN, "Forbidden", "Insufficient role for this operation.");
    }

    @ExceptionHandler(Exception.class)
    ProblemDetail fallback(Exception ex) {
        LOG.error("Unhandled error correlationId={} type={}",
            CorrelationIdFilter.currentCorrelationId(), ex.getClass().getSimpleName(), ex);
        return problem(HttpStatus.INTERNAL_SERVER_ERROR, "Internal error",
            "An unexpected error occurred. Reference correlationId for support.");
    }

    private static ProblemDetail problem(HttpStatus status, String title, String detail) {
        ProblemDetail pd = ProblemDetail.forStatus(status);
        pd.setTitle(title);
        pd.setDetail(detail);
        pd.setProperty("correlationId", CorrelationIdFilter.currentCorrelationId());
        return pd;
    }
}
