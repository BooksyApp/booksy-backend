package com.booksy.support.controller;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.support.dto.CreateTicketRequest;
import com.booksy.support.dto.ReplyRequest;
import com.booksy.support.dto.TicketThread;
import com.booksy.support.dto.TicketView;
import com.booksy.support.service.SupportTicketService;

/**
 * A signed-in customer, owner or team member's own tickets. Identity is the edge-verified
 * X-User-Id; there is deliberately no businessId in the path or body, so the tenant filter
 * has nothing to second-guess and a caller cannot name a salon that is not theirs.
 */
@RestController
@RequestMapping("/api/support/tickets")
@RequiredArgsConstructor
public class SupportTicketController {

    private final SupportTicketService service;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public TicketView create(@RequestHeader(value = "X-User-Id", required = false) String userId,
                             @RequestBody CreateTicketRequest body) {
        return service.create(uid(userId), body);
    }

    @GetMapping
    public List<TicketView> list(@RequestHeader(value = "X-User-Id", required = false) String userId) {
        return service.list(uid(userId));
    }

    @GetMapping("/{ref}")
    public TicketThread get(@RequestHeader(value = "X-User-Id", required = false) String userId,
                            @PathVariable String ref) {
        return service.get(uid(userId), ref);
    }

    @PostMapping("/{ref}/replies")
    public TicketThread reply(@RequestHeader(value = "X-User-Id", required = false) String userId,
                              @PathVariable String ref, @RequestBody ReplyRequest body) {
        return service.reply(uid(userId), ref, body.body());
    }

    private static long uid(String header) {
        try {
            return Long.parseLong(header == null ? "" : header.trim());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
    }
}
