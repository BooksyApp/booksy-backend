package com.booksy.platform.web;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;

/**
 * The single error contract for the whole API.
 *
 * Replaces the four per-module {@code *GlobalExceptionHandler} classes (booking,
 * catalog, staff, timeoff) — each declared {@code @ExceptionHandler(Exception.class)}
 * with no package selector, so Spring picked one non-deterministically and the same
 * failure could return a {@code ProblemDetail} or a hand-built map, sometimes echoing
 * {@code ex.getMessage()} (SQL fragments, constraint names, stack detail) to the
 * caller (#37, #41).
 *
 * Rules here:
 *  - Every response body is an RFC 7807 {@link ProblemDetail}.
 *  - 5xx bodies never contain exception text; the detail is logged server-side only.
 *  - 4xx bodies carry only developer-authored reasons (the {@code reason} of a
 *    {@link ResponseStatusException}) or field-level validation messages.
 */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
@Slf4j
public class GlobalExceptionHandler {

    @ExceptionHandler(ResponseStatusException.class)
    public ProblemDetail handleResponseStatus(ResponseStatusException ex) {
        HttpStatus status = HttpStatus.valueOf(ex.getStatusCode().value());
        ProblemDetail pd = ProblemDetail.forStatus(status);
        pd.setDetail(ex.getReason() != null ? ex.getReason() : status.getReasonPhrase());
        if (status.is5xxServerError()) {
            log.error("5xx ResponseStatusException", ex);
            pd.setDetail(status.getReasonPhrase()); // never leak a server-side reason string
        }
        return pd;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ProblemDetail handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(e -> e.getField() + ": " + e.getDefaultMessage())
                .reduce((a, b) -> a + "; " + b)
                .orElse("Validation failed");
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, message);
    }

    /**
     * Malformed input — all client mistakes, so 400 not 500. Covers malformed JSON,
     * wrong-typed path/query params, missing required params, and — the controllers that
     * still parse a raw {@code Map<String,Object>} body by hand (#42, #43) —
     * {@code NumberFormatException} (a subtype of IllegalArgumentException) from
     * {@code Integer.parseInt}/{@code Long.parseLong}/{@code Double.parseDouble} and
     * {@code DateTimeParseException} from {@code LocalDate.parse}/{@code LocalTime.parse}.
     */
    @ExceptionHandler({
            HttpMessageNotReadableException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestParameterException.class,
            IllegalArgumentException.class,
            java.time.format.DateTimeParseException.class
    })
    public ProblemDetail handleBadRequest(Exception ex) {
        log.debug("400 bad request: {}", ex.toString());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Malformed or invalid request");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleConflict(DataIntegrityViolationException ex) {
        log.warn("409 data integrity violation", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "The request conflicts with the current state of the resource");
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleGeneric(Exception ex) {
        log.error("Unhandled exception", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred");
    }
}
