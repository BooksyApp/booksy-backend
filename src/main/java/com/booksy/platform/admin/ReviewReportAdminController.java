package com.booksy.platform.admin;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/** Platform admins decide on reported reviews: take, hide or reject. */
@RestController
@RequestMapping("/api/admin/review-reports")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
@IdsOut(value = PublicIdKind.REVIEW, skip = true)
public class ReviewReportAdminController {

    private final ReviewReportAdminService service;

    @GetMapping
    public List<Map<String, Object>> list(@RequestParam(required = false) String status) {
        return service.list(status);
    }

    @PutMapping("/{ref}")
    public ResponseEntity<Void> act(Authentication auth, @PathVariable String ref, @RequestBody Map<String, Object> body) {
        service.act(auth == null ? "unknown" : auth.getName(), ref,
                body.get("action") == null ? null : String.valueOf(body.get("action")),
                body.get("note") == null ? null : String.valueOf(body.get("note")));
        return ResponseEntity.noContent().build();
    }
}
