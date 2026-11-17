package com.booksy.staff.portfolio;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.staff.api.PortfolioPhoto;

/**
 * FG-W2-29: a specialist's "Works" gallery, managed from the hub. Upload first (POST
 * /api/uploads, purpose STAFF_PORTFOLIO), then attach it here. The tenant filter checks the
 * salon in the path (owner, or a team role with TEAM for changes); the service checks the
 * staff member is that salon's.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/staff/{staffId}/portfolio")
@IdsOut(PublicIdKind.STAFF_PORTFOLIO_PHOTO)
public class StaffPortfolioController {

    private final StaffPortfolioService portfolio;
    private final JdbcTemplate jdbc;

    public StaffPortfolioController(StaffPortfolioService portfolio, JdbcTemplate jdbc) {
        this.portfolio = portfolio;
        this.jdbc = jdbc;
    }

    @GetMapping
    public List<PortfolioPhoto> list(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId) {
        return portfolio.list(businessId, staffId);
    }

    public record AddPhoto(String upload, String caption, @IdOf(PublicIdKind.SERVICE) Long serviceId) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public PortfolioPhoto add(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
            @RequestBody AddPhoto body, Authentication auth) {
        if (body == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing body");
        return portfolio.add(businessId, staffId, userId(auth), body.upload(), body.caption(), body.serviceId());
    }

    public record UpdatePhoto(String caption, @IdOf(PublicIdKind.SERVICE) Long serviceId) {}

    @PutMapping("/{photoId}")
    public PortfolioPhoto update(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
            @PathVariable @IdOf(PublicIdKind.STAFF_PORTFOLIO_PHOTO) long photoId, @RequestBody UpdatePhoto body) {
        if (body == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing body");
        return portfolio.update(businessId, staffId, photoId, body.caption(), body.serviceId());
    }

    @DeleteMapping("/{photoId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
            @PathVariable @IdOf(PublicIdKind.STAFF_PORTFOLIO_PHOTO) long photoId) {
        portfolio.delete(businessId, staffId, photoId);
    }

    public record Order(@IdOf(PublicIdKind.STAFF_PORTFOLIO_PHOTO) List<Long> ids) {}

    @PutMapping("/order")
    public List<PortfolioPhoto> reorder(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
            @RequestBody Order body) {
        return portfolio.reorder(businessId, staffId, body == null ? null : body.ids());
    }

    private long userId(Authentication auth) {
        Long id = jdbc.query("SELECT id FROM users WHERE LOWER(email) = LOWER(?)",
                rs -> rs.next() ? rs.getLong(1) : null, auth == null ? "" : auth.getName());
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return id;
    }
}
