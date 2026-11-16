package com.booksy.platform.ids.web;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * UUID migration, phase 2 gate: reports every JSON response that still carries an internal
 * numeric id ({@link NumericIdScanner}).
 *
 * {@code booqi.ids.leak-guard} = {@code off} (default, zero cost) | {@code log} (WARN + response
 * header {@code X-Booqi-Id-Leak: <count> <first path>}, which the authz matrix counts) |
 * {@code fail} (500 — for tests). Phase 2 is done when a full matrix run sees no header.
 */
@ControllerAdvice
public class NumericIdLeakGuard implements ResponseBodyAdvice<Object> {

    private static final Logger log = LoggerFactory.getLogger(NumericIdLeakGuard.class);
    public static final String HEADER = "X-Booqi-Id-Leak";

    private final ObjectMapper mapper;
    private final String mode;
    private final Set<String> allowed;

    public NumericIdLeakGuard(ObjectMapper mapper, @Value("${booqi.ids.leak-guard:off}") String mode,
            @Value("${booqi.ids.leak-guard-allow:}") String allow) {
        this.mapper = mapper;
        this.mode = mode == null ? "off" : mode.trim().toLowerCase();
        this.allowed = Arrays.stream(allow.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return !"off".equals(mode);
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
            Class<? extends HttpMessageConverter<?>> converterType, ServerHttpRequest request,
            ServerHttpResponse response) {
        if (body == null || contentType == null || !contentType.getSubtype().contains("json")) return body;
        List<String> leaks;
        try {
            JsonNode tree = body instanceof String s ? mapper.readTree(s) : mapper.valueToTree(body);
            leaks = NumericIdScanner.leaks(tree, allowed);
        } catch (Exception e) {
            return body; // not inspectable — never break a response over the guard
        }
        if (leaks.isEmpty()) return body;
        String route = request.getMethod() + " " + request.getURI().getPath();
        log.warn("ID-LEAK {} numeric id(s) in {} — {}", leaks.size(), route, leaks.subList(0, Math.min(5, leaks.size())));
        if ("fail".equals(mode)) throw new IllegalStateException("Numeric id in response: " + route + " " + leaks.get(0));
        response.getHeaders().add(HEADER, leaks.size() + " " + leaks.get(0));
        return body;
    }
}
