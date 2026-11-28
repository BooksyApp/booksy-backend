package com.booksy.business.config;

import java.io.IOException;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.context.annotation.Lazy;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.booksy.business.api.SalonSlugs;
import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * Lets every public salon endpoint take the salon's slug ({@code krakow-cuts_482913})
 * where it took the numeric id: {@code /api/public/studios/{ref}/...} is rewritten to the
 * id before routing, so the dozen controllers under that path need no change. Runs first,
 * before anything parses and caches the request path.
 *
 * UUID migration (phase 1): a canonical UUID is the salon's public id, not a slug. It is
 * resolved through {@link PublicIds} and rewritten to the internal id like a slug, so every
 * controller under the path (including ones that bind {@code int studioId}) accepts it; an
 * unknown UUID is a 404. Plain numbers still pass through untouched.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SalonSlugFilter extends OncePerRequestFilter {

    private static final Pattern PUBLIC_SALON = Pattern.compile("^(/api/public/(?:studios|salons)/)([^/]+)(.*)$");

    /** Collection routes under /salons that are not a salon reference (a real slug always ends in _code). */
    private static final java.util.Set<String> RESERVED = java.util.Set.of("trending", "next-free-slots", "showcase", "featured-reviews", "campaigns", "stories", "story-media");

    private final SalonSlugs slugs;
    private final PublicIds publicIds;

    public SalonSlugFilter(SalonSlugs slugs, @Lazy PublicIds publicIds) {
        this.slugs = slugs;
        this.publicIds = publicIds;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String uri = request.getRequestURI();
        Matcher m = PUBLIC_SALON.matcher(uri);
        if (!m.matches() || m.group(2).chars().allMatch(Character::isDigit) || RESERVED.contains(m.group(2))) {
            chain.doFilter(request, response);
            return;
        }
        String ref = java.net.URLDecoder.decode(m.group(2), java.nio.charset.StandardCharsets.UTF_8);
        Optional<Long> id = IdRef.isCanonicalUuid(ref)
                ? publicIds.find(PublicIdKind.BUSINESS, UUID.fromString(ref))
                : slugs.resolve(ref);
        if (id.isEmpty()) {
            response.sendError(HttpServletResponse.SC_NOT_FOUND, "Salon not found");
            return;
        }
        String rewritten = m.group(1) + id.get() + m.group(3);
        // Error bodies echo the request path as `instance`; keep the public one, never the numeric id.
        request.setAttribute(com.booksy.platform.web.OriginalPathProblemInstanceAdvice.ORIGINAL_URI_ATTRIBUTE, uri);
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
