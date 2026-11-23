package com.booksy.platform.web;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.booksy.platform.api.ClientPlatform;
import com.booksy.platform.api.ClientPlatforms;

/**
 * Reads the optional {@code X-PLATFORM} header once per request, stores the parsed
 * {@link ClientPlatform} as a request attribute and in the MDC ({@code clientPlatform}).
 * Nothing is echoed back and a bad value never fails the request.
 *
 * SECURITY: the header is client-supplied and untrusted. Informational only; never use it
 * for authorization decisions.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class ClientPlatformFilter extends OncePerRequestFilter {

    public static final String HEADER = "X-PLATFORM";
    public static final String MDC_KEY = "clientPlatform";

    private static final Logger log = LoggerFactory.getLogger(ClientPlatformFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String raw = request.getHeader(HEADER);
        ClientPlatform platform = ClientPlatform.parse(raw);
        if (platform == ClientPlatform.UNKNOWN && raw != null && !raw.isBlank() && log.isDebugEnabled()) {
            log.debug("Unrecognised {} header value: {}", HEADER, sanitize(raw));
        }
        request.setAttribute(ClientPlatforms.REQUEST_ATTRIBUTE, platform);
        MDC.put(MDC_KEY, platform.name());
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(MDC_KEY);
        }
    }

    private static String sanitize(String raw) {
        String t = raw.length() > 32 ? raw.substring(0, 32) : raw;
        return t.replaceAll("[^\\x20-\\x7E]", "?");
    }
}
