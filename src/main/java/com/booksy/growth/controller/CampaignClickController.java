package com.booksy.growth.controller;

import java.net.URI;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.business.api.SalonSlugs;
import com.booksy.growth.service.CampaignLinks;

/**
 * FG-B-07: the link in a campaign message. Public (the signed token is the credential): counts
 * the click for that recipient, then sends the visitor to the sending salon's page, tagged
 * ?src=campaign so a booking made from it is counted as the salon's own. A bad token still
 * lands on the site's home page, and tells the caller nothing.
 */
@RestController
@RequestMapping("/api/public/campaign-click")
public class CampaignClickController {

    private final CampaignLinks links;
    private final JdbcTemplate jdbc;
    private final SalonSlugs slugs;

    public CampaignClickController(CampaignLinks links, JdbcTemplate jdbc, SalonSlugs slugs) {
        this.links = links;
        this.jdbc = jdbc;
        this.slugs = slugs;
    }

    @GetMapping("/{token}")
    public ResponseEntity<Void> click(@PathVariable String token) {
        String home = links.siteUrl().isBlank() ? "/" : links.siteUrl() + "/";
        var id = links.verify(token);
        if (id.isEmpty()) return redirect(home);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "UPDATE marketing_campaign_recipients r SET click_count = r.click_count + 1, "
                        + "first_clicked_at = COALESCE(r.first_clicked_at, NOW()), last_clicked_at = NOW() "
                        + "FROM marketing_campaigns c WHERE r.id = ? AND r.status = 'SENT' AND c.id = r.campaign_id "
                        + "RETURNING c.business_id",
                id.getAsLong());
        if (rows.isEmpty() || !(rows.get(0).get("business_id") instanceof Number n)) return redirect(home);
        String ref = slugs.slugFor(n.longValue()).orElseGet(() -> {
            List<String> pid = jdbc.queryForList("SELECT public_id::text FROM businesses WHERE id = ?", String.class, n.longValue());
            return pid.isEmpty() ? "" : pid.get(0);
        });
        return redirect(ref.isBlank() ? home : links.siteUrl() + "/salon/" + ref + "?src=campaign");
    }

    private static ResponseEntity<Void> redirect(String to) {
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, URI.create(to).toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store").build();
    }
}
