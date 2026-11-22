package com.booksy.messaging.controller;

import java.util.List;
import java.util.UUID;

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

import com.booksy.messaging.dto.MessagingDto.ConversationSummary;
import com.booksy.messaging.dto.MessagingDto.ConversationThread;
import com.booksy.messaging.dto.MessagingDto.MessageView;
import com.booksy.messaging.dto.MessagingDto.ReportCreated;
import com.booksy.messaging.dto.MessagingDto.ReportRequest;
import com.booksy.messaging.dto.MessagingDto.SendMessageRequest;
import com.booksy.messaging.service.MessagingService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * The customer's side. Identity is the edge-verified X-User-Id; the salon is named by its public
 * id in the path and the thread by its public id, and the service only returns threads that
 * belong to that caller. Deliberately no businessId field in a body.
 */
@RestController
@RequestMapping("/api/messaging")
@RequiredArgsConstructor
public class MessagingController {

    private final MessagingService service;

    @PostMapping("/salons/{salonId}/conversation")
    public ConversationThread open(@RequestHeader(value = "X-User-Id", required = false) String userId,
                                   @PathVariable @IdOf(PublicIdKind.BUSINESS) long salonId) {
        return service.open(uid(userId), salonId);
    }

    @GetMapping("/conversations")
    public List<ConversationSummary> list(@RequestHeader(value = "X-User-Id", required = false) String userId) {
        return service.customerList(uid(userId));
    }

    /** The badge: unread messages across the caller's own conversations. */
    @GetMapping("/unread-count")
    public java.util.Map<String, Integer> unread(@RequestHeader(value = "X-User-Id", required = false) String userId) {
        return java.util.Map.of("unread", service.customerUnread(uid(userId)));
    }

    @PostMapping("/read-all")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void readAll(@RequestHeader(value = "X-User-Id", required = false) String userId) {
        service.customerMarkAllRead(uid(userId));
    }

    @PostMapping("/conversations/{conversationId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(@RequestHeader(value = "X-User-Id", required = false) String userId,
                     @PathVariable String conversationId) {
        service.customerMarkRead(uid(userId), uuid(conversationId));
    }

    @GetMapping("/conversations/{conversationId}")
    public ConversationThread get(@RequestHeader(value = "X-User-Id", required = false) String userId,
                                  @PathVariable String conversationId) {
        return service.customerGet(uid(userId), uuid(conversationId));
    }

    @PostMapping("/conversations/{conversationId}/messages")
    @ResponseStatus(HttpStatus.CREATED)
    public MessageView send(@RequestHeader(value = "X-User-Id", required = false) String userId,
                            @PathVariable String conversationId, @RequestBody SendMessageRequest body) {
        return service.customerSend(uid(userId), uuid(conversationId), body == null ? null : body.body());
    }

    @PostMapping("/conversations/{conversationId}/reports")
    @ResponseStatus(HttpStatus.CREATED)
    public ReportCreated report(@RequestHeader(value = "X-User-Id", required = false) String userId,
                                @PathVariable String conversationId, @RequestBody(required = false) ReportRequest body) {
        return service.customerReport(uid(userId), uuid(conversationId), body == null ? null : body.reason());
    }

    static long uid(String header) {
        try {
            return Long.parseLong(header == null ? "" : header.trim());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
    }

    static UUID uuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conversation not found");
        }
    }
}
