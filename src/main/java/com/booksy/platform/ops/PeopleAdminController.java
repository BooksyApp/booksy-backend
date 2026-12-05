package com.booksy.platform.ops;

import java.util.List;
import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Back-office people finder + account card + one-click fixes (FULL admins only, see AdminAccess). */
@RestController
@RequestMapping("/api/admin/people")
@PreAuthorize("hasRole('ADMIN')")
public class PeopleAdminController {

    private final PeopleService people;

    public PeopleAdminController(PeopleService people) {
        this.people = people;
    }

    @GetMapping("/lookup")
    public List<Map<String, Object>> lookup(@RequestParam(name = "q", required = false) String q) {
        return people.lookup(q);
    }

    @GetMapping("/by-email")
    public Map<String, Object> byEmail(@RequestParam("email") String email) {
        return people.cardByEmail(email);
    }

    @GetMapping("/{userId}/card")
    public Map<String, Object> card(@PathVariable long userId) {
        return people.card(userId);
    }

    @PostMapping("/{userId}/actions")
    public Map<String, Object> act(Authentication auth, @PathVariable long userId, @RequestBody Map<String, Object> body) {
        Object a = body.get("action");
        Object n = body.get("note");
        return people.act(auth == null || auth.getName() == null ? "unknown" : auth.getName(), userId,
                a == null ? null : a.toString(), n == null ? null : n.toString());
    }
}
