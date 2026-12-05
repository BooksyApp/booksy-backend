package com.booksy.business.controller;

import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.business.dto.PublicStudioDetailDto;
import com.booksy.business.dto.PublicStudioDto;
import com.booksy.business.service.PublicStudioService;
import com.booksy.moderation.api.CustomerBlocksApi;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Public studio discovery for the customer app. #72: all SQL / assembly lives in
 * {@link PublicStudioService}; this is only the HTTP mapping.
 */
@RestController
@RequestMapping("/api/public/studios")
@IdsOut(value = PublicIdKind.BUSINESS, nested = {@IdsOut.Nest(key = "services", kind = PublicIdKind.SERVICE), @IdsOut.Nest(key = "staff", kind = PublicIdKind.STAFF), @IdsOut.Nest(key = "reviews", kind = PublicIdKind.REVIEW)})
public class PublicStudioController {

    private final PublicStudioService studios;
    private final CustomerBlocksApi blocks;
    private com.booksy.platform.ops.SearchLogService searchLog;

    public PublicStudioController(PublicStudioService studios) {
        this(studios, CustomerBlocksApi.none());
    }

    @Autowired
    public PublicStudioController(PublicStudioService studios, CustomerBlocksApi blocks) {
        this.studios = studios;
        this.blocks = blocks;
    }

    /** Optional: records what was searched (anonymous, fire-and-forget); absent in plain unit tests. */
    @Autowired(required = false)
    void setSearchLog(com.booksy.platform.ops.SearchLogService searchLog) {
        this.searchLog = searchLog;
    }

    @GetMapping
    public List<PublicStudioDto> listStudios(
            @RequestParam(required = false, defaultValue = "") String query,
            @RequestParam(required = false) Double minLat,
            @RequestParam(required = false) Double maxLat,
            @RequestParam(required = false) Double minLng,
            @RequestParam(required = false) Double maxLng,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false, defaultValue = "false") boolean openNow,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String date,
            @RequestParam(required = false) String from,
            @RequestParam(required = false) String to,
            @RequestParam(required = false) String country,
            @RequestParam(required = false) String city,
            @RequestParam(required = false) String tod,
            // UI2-WEBA-004: the web's URL uses ?open=1 and ?time=evening|HH:mm — accept them as aliases.
            @RequestParam(required = false) String open,
            @RequestParam(required = false) String time) {
        if (open != null && ("1".equals(open) || "true".equalsIgnoreCase(open))) openNow = true;
        if (time != null && !time.isBlank()) {
            String t = time.trim().toLowerCase(java.util.Locale.ROOT);
            if (t.matches("morning|afternoon|evening")) {
                if (tod == null || tod.isBlank()) tod = t;
            } else if (from == null || from.isBlank()) {
                from = time.trim();
            }
        }
        java.time.LocalDate day = null;
        java.time.LocalTime fromTime = null;
        java.time.LocalTime toTime = null;
        try {
            if (date != null && !date.isBlank()) day = java.time.LocalDate.parse(date.trim());
            if (from != null && !from.isBlank()) fromTime = java.time.LocalTime.parse(from.trim());
            if (to != null && !to.isBlank()) toTime = java.time.LocalTime.parse(to.trim());
        } catch (java.time.format.DateTimeParseException e) {
            throw new org.springframework.web.server.ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "date must be YYYY-MM-DD and from/to HH:mm");
        }
        // Search panel "NƏ VAXT": a time of day is a window; explicit from/to still win.
        if (tod != null && !tod.isBlank()) {
            java.time.LocalTime[] w = TimeOfDay.window(tod);
            if (w == null) {
                throw new org.springframework.web.server.ResponseStatusException(
                        HttpStatus.BAD_REQUEST, "tod must be morning, afternoon or evening");
            }
            if (fromTime == null) fromTime = w[0];
            if (toTime == null) toTime = w[1];
            // A time of day needs a day; none given means today in the salon market.
            if (day == null) day = java.time.LocalDate.now(TimeOfDay.MARKET_ZONE);
        }
        List<PublicStudioDto> found = studios.listStudios(query, minLat, maxLat, minLng, maxLng, limit, openNow, q, day,
                fromTime, toTime, country, city);
        if (searchLog != null) {
            String typed = query != null && !query.isBlank() ? query : q;
            if (typed != null && !typed.isBlank()) searchLog.record(typed, found.size());   // never throws
        }
        return found;
    }

    @GetMapping("/{studioId}")
    public PublicStudioDetailDto getStudio(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId, @RequestParam(defaultValue = "true") boolean nextFree,
            Authentication auth) {
        // A signed-in customer (optional bearer token) does not see reviews by authors they hid.
        java.util.Set<Long> hidden = blocks.forPrincipal(auth == null ? null : auth.getName()).users();
        return studios.findStudio(studioId, nextFree, hidden).orElseThrow(StudioNotFoundException::new);
    }

    /** FG-W2-29: the salon's specialists' "Works" photos, flat (each carries its staffId). */
    @GetMapping("/{studioId}/portfolio")
    @IdsOut(PublicIdKind.STAFF_PORTFOLIO_PHOTO)
    public List<com.booksy.staff.api.PortfolioPhoto> getPortfolio(@PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId) {
        return studios.portfolio(studioId).orElseThrow(StudioNotFoundException::new);
    }

    /** FG-W2-29: one specialist's "Works" photos (404 unless an active member of this salon). */
    @GetMapping("/{studioId}/staff/{staffId}/portfolio")
    @IdsOut(PublicIdKind.STAFF_PORTFOLIO_PHOTO)
    public List<com.booksy.staff.api.PortfolioPhoto> getStaffPortfolio(
            @PathVariable @IdOf(PublicIdKind.BUSINESS) long studioId,
            @PathVariable @IdOf(PublicIdKind.STAFF) long staffId) {
        return studios.staffPortfolio(studioId, staffId).orElseThrow(StudioNotFoundException::new);
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    private static class StudioNotFoundException extends RuntimeException {}
}
