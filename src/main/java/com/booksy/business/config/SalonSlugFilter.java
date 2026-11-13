package com.booksy.business.config;

import java.io.IOException;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.booksy.business.api.SalonSlugs;

/**
 * Lets every public salon endpoint take the salon's slug ({@code krakow-cuts_482913})
 * where it took the numeric id: {@code /api/public/studios/{ref}/...} is rewritten to the
 * id before routing, so the dozen controllers under that path need no change. Runs first,
 * before anything parses and caches the request path.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SalonSlugFilter extends OncePerRequestFilter {

    private static final Pattern PUBLIC_SALON = Pattern.compile("^(/api/public/(?:studios|salons)/)([^/]+)(.*)$");

    private final SalonSlugs slugs;

    public SalonSlugFilter(SalonSlugs slugs) {
        this.slugs = slugs;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String uri = request.getRequestURI();
        Matcher m = PUBLIC_SALON.matcher(uri);
        if (!m.matches() || m.group(2).chars().allMatch(Character::isDigit)) {
            chain.doFilter(request, response);
            return;
        }
        String ref = java.net.URLDecoder.decode(m.group(2), java.nio.charset.StandardCharsets.UTF_8);
        Optional<Long> id = slugs.resolve(ref);
        if (id.isEmpty()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND, "Salon not found");
            return;
        }
        String rewritten = m.group(1) + id.get() + m.group(3);
        chain.doFilter(new HttpServletRequestWrapper(request) {
            @Override
            public String getRequestURI() {
                return rewritten;
            }

            @Override
            public StringBuffer getRequestURL() {
                StringBuffer url = new StringBuffer(super.getRequestURL());
                int at = url.indexOf(uri);
                return at < 0 ? url : url.replace(at, at + uri.length(), rewritten);
            }

            @Override
            public String getServletPath() {
                return rewritten;
            }

            @Override
            public String getPathInfo() {
                return null;
            }
        }, response);
    }
}
