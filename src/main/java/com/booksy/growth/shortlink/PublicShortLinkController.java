package com.booksy.growth.shortlink;

import java.net.URI;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.security.IpOrigin;

/**
 * The short link a flyer, QR code or DM carries. Public and rate limited like the rest of /api/public; always a 302
 * (an unknown or switched-off code goes to the home page), and it tells the caller nothing else.
 */
@RestController
@RequestMapping("/api/public/go")
public class PublicShortLinkController {

    private final ShortLinkService links;
    private final boolean trustForwardedFor;

    public PublicShortLinkController(ShortLinkService links,
            @Value("${rate-limit.trust-forwarded-for:true}") boolean trustForwardedFor) {
        this.links = links;
        this.trustForwardedFor = trustForwardedFor;
    }

    @GetMapping("/{code}")
    public ResponseEntity<Void> go(@PathVariable String code, HttpServletRequest req) {
        String to;
        try {
            to = links.resolveAndRecord(code, IpOrigin.clientIp(req, trustForwardedFor), req.getHeader(HttpHeaders.USER_AGENT));
        } catch (RuntimeException e) {
            to = links.siteUrl() + "/";
        }
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, URI.create(to).toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store").build();
    }
}
