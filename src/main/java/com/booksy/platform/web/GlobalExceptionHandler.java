package com.booksy.platform.web;

import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.util.StringUtils;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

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

    @ExceptionHandler(CodedStatusException.class)
    public ProblemDetail handleCoded(CodedStatusException ex) {
        ProblemDetail pd = handleResponseStatus(ex);
        pd.setProperty("code", ex.getCode());
        ex.getExtras().forEach(pd::setProperty);
        return pd;
    }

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

    @ExceptionHandler(com.booksy.platform.settings.SignupsClosedException.class)
    public ProblemDetail handleSignupsClosed(com.booksy.platform.settings.SignupsClosedException ex) {
        ProblemDetail pd = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
        pd.setProperty("code", com.booksy.platform.settings.SignupsClosedException.CODE);
        pd.setProperty("messages", ex.messages());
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
        // UUID phase 2: an unknown public id inside a JSON body (IdOfJsonModule) arrives wrapped
        // in HttpMessageNotReadableException; it is a 404 like the same id in the path.
        for (Throwable c = ex.getCause(); c != null; c = c.getCause()) {
            if (c instanceof com.booksy.platform.ids.api.PublicIdNotFoundException nf) return handlePublicIdNotFound(nf);
        }
        log.debug("400 bad request: {}", ex.toString());
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Malformed or invalid request");
    }

    /** UUID migration: an unknown public id, or one of another salon — the same 404 for both. */
    @ExceptionHandler(com.booksy.platform.ids.api.PublicIdNotFoundException.class)
    public ProblemDetail handlePublicIdNotFound(com.booksy.platform.ids.api.PublicIdNotFoundException ex) {
        log.debug("404 public id: {}", ex.getMessage());
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Not found");
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleConflict(DataIntegrityViolationException ex) {
        // Race backstop for the one-account-per-email/phone rule: same coded 409 as the service checks.
        String text = String.valueOf(ex.getMostSpecificCause().getMessage());
        if (text.contains("uq_users_email_lower") || text.contains("users_email_key")) {
            return handleCoded(com.booksy.platform.identity.IdentityNormalizer.emailTaken());
        }
        if (text.contains("uq_users_phone")) {
            return handleCoded(com.booksy.platform.identity.IdentityNormalizer.phoneTaken());
        }
        log.warn("409 data integrity violation", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "The request conflicts with the current state of the resource");
    }

    /**
     * #492: a request for a path with no handler is a 404, not a server fault. Without
     * this it fell through to {@link #handleGeneric} and every probe of an unmapped
     * public path answered 500.
     */
    @ExceptionHandler({NoHandlerFoundException.class, NoResourceFoundException.class})
    public ProblemDetail handleNoHandler(Exception ex) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "No handler for this path");
    }

    /**
     * Wrong method / media type. These already carry the right status (405, 415, 406) and
     * headers such as {@code Allow}; the catch-all below used to turn them into a 500, which
     * hid a client calling DELETE on a POST-only route behind "An unexpected error occurred".
     */
    @ExceptionHandler({
        HttpRequestMethodNotSupportedException.class,
        HttpMediaTypeNotSupportedException.class,
        HttpMediaTypeNotAcceptableException.class
    })
    public ResponseEntity<ProblemDetail> handleSpringErrorResponse(Exception ex) {
        ErrorResponse er = (ErrorResponse) ex;
        return ResponseEntity.status(er.getStatusCode()).headers(er.getHeaders()).body(er.getBody());
    }

    @ExceptionHandler(Exception.class)
    public ProblemDetail handleGeneric(Exception ex) {
        // #492: an exception annotated @ResponseStatus carries a status the throwing code
        // chose deliberately. This advice is HIGHEST_PRECEDENCE, so it runs before Spring's
        // ResponseStatusExceptionResolver and used to bury every one of them under a 500 —
        // PublicStudioController's StudioNotFoundException(@ResponseStatus(NOT_FOUND)) came
        // back as "An unexpected error occurred". Honour the annotation before falling back.
        ResponseStatus rs = AnnotatedElementUtils.findMergedAnnotation(ex.getClass(), ResponseStatus.class);
        if (rs != null) {
            HttpStatus status = rs.code();
            ProblemDetail pd = ProblemDetail.forStatus(status);
            if (status.is5xxServerError()) {
                log.error("5xx @ResponseStatus exception", ex);
                pd.setDetail(status.getReasonPhrase());   // never leak server-side detail
            } else {
                pd.setDetail(StringUtils.hasText(rs.reason()) ? rs.reason() : status.getReasonPhrase());
            }
            return pd;
        }
        log.error("Unhandled exception", ex);
        return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "An unexpected error occurred");
    }
}
