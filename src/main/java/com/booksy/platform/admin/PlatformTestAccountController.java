package com.booksy.platform.admin;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * The "Test account" switch on a salon or a user. A test account's email goes to the test
 * sink instead of the real SMTP provider, and a test salon is hidden from the marketplace.
 */
@RestController
@RequestMapping("/api/admin")
@PreAuthorize("hasRole('ADMIN')")
@RequiredArgsConstructor
public class PlatformTestAccountController {

    private final PlatformAdminService admin;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    @PutMapping("/businesses/{id}/test")
    public ResponseEntity<Void> business(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                         @RequestBody Map<String, Object> body) {
        return set(auth, "businesses", "business", id, body);
    }

    @PutMapping("/users/{id}/test")
    public ResponseEntity<Void> user(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id,
                                     @RequestBody Map<String, Object> body) {
        return set(auth, "users", "user", id, body);
    }

    private ResponseEntity<Void> set(Authentication auth, String table, String kind, long id, Map<String, Object> body) {
        boolean test = Boolean.TRUE.equals(body.get("test"));
        int rows = jdbc.update("UPDATE " + table + " SET is_test = ? WHERE id = ?", test, id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Not found");
        admin.audit(auth == null ? "unknown" : auth.getName(), kind + (test ? ".mark-test" : ".unmark-test"),
                kind, String.valueOf(id), null);
        return ResponseEntity.noContent().build();
    }
}
