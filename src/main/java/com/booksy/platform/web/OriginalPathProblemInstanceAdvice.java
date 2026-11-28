package com.booksy.platform.web;

import java.net.URI;

import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * A filter that rewrites a public salon reference (slug / public UUID) to the internal numeric id
 * keeps the path the client actually called in {@link #ORIGINAL_URI_ATTRIBUTE}. The problem+json
 * {@code instance} is derived from the rewritten path, which would leak the internal id; this
 * puts the original (public) path back. Runs last so it wins over anything else.
 */
@ControllerAdvice
@Order(Ordered.LOWEST_PRECEDENCE)
public class OriginalPathProblemInstanceAdvice implements ResponseBodyAdvice<Object> {

    public static final String ORIGINAL_URI_ATTRIBUTE = "com.booksy.originalRequestUri";

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
            Class<? extends HttpMessageConverter<?>> converterType, ServerHttpRequest request, ServerHttpResponse response) {
        if (body instanceof ProblemDetail pd && request instanceof ServletServerHttpRequest servlet) {
            Object original = servlet.getServletRequest().getAttribute(ORIGINAL_URI_ATTRIBUTE);
            if (original instanceof String s) {
                try {
                    pd.setInstance(URI.create(s));
                } catch (IllegalArgumentException ignored) {
                    // keep Spring's default
                }
            }
        }
        return body;
    }
}
