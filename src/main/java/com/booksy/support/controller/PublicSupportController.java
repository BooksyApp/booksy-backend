package com.booksy.support.controller;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.support.dto.GuestTicketRequest;
import com.booksy.support.dto.ReplyRequest;
import com.booksy.support.dto.TicketThread;
import com.booksy.support.dto.TicketView;
import com.booksy.support.service.SupportTicketService;

/**
 * Support without an account. Creation is throttled by RateLimitFilter (strict per-IP tier)
 * and a honeypot; reading and replying require the signed token from the email link.
 */
@RestController
@RequestMapping("/api/public/support/tickets")
@RequiredArgsConstructor
public class PublicSupportController {

    private final SupportTicketService service;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody GuestTicketRequest body) {
        TicketView t = service.createAsGuest(body);
        // The honeypot path returns no ticket; the response shape is the same either way.
        return Map.of("ref", t == null ? "BQ-00000" : t.ref(), "status", "NEW");
    }

    @GetMapping("/{ref}")
    public TicketThread get(@PathVariable String ref, @RequestParam("t") String token) {
        return service.guestGet(ref, token);
    }

    @PostMapping("/{ref}/replies")
    public TicketThread reply(@PathVariable String ref, @RequestParam("t") String token,
                              @RequestBody ReplyRequest body) {
        return service.guestReply(ref, token, body.body());
    }
}
