package com.booksy.messaging.controller;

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

import com.booksy.messaging.dto.MessagingDto.MessageView;
import com.booksy.messaging.dto.MessagingDto.ReportCreated;
import com.booksy.messaging.dto.MessagingDto.ReportRequest;
import com.booksy.messaging.dto.MessagingDto.SalonConversationSummary;
import com.booksy.messaging.dto.MessagingDto.SalonConversationThread;
import com.booksy.messaging.dto.MessagingDto.SendMessageRequest;
import com.booksy.messaging.service.MessagingService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * The salon's inbox. The path's businessId is checked by the tenant filter (the caller must
 * work at this salon) and by TeamPermissions (CLIENTS_VIEW, the same right that opens the client
 * list). The service then only returns this salon's threads.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/messages")
@RequiredArgsConstructor
public class SalonMessagingController {

    private final MessagingService service;

    @GetMapping("/conversations")
    public List<SalonConversationSummary> list(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId) {
        return service.salonList(businessId);
    }

    @GetMapping("/conversations/{conversationId}")
    public SalonConversationThread get(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
                                       @PathVariable String conversationId) {
        return service.salonGet(businessId, MessagingController.uuid(conversationId));
    }

    @PostMapping("/conversations/{conversationId}/messages")
    @ResponseStatus(HttpStatus.CREATED)
    public MessageView reply(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
                             @RequestHeader(value = "X-User-Id", required = false) String userId,
                             @PathVariable String conversationId, @RequestBody SendMessageRequest body) {
        return service.salonSend(businessId, MessagingController.uid(userId),
                MessagingController.uuid(conversationId), body == null ? null : body.body());
    }

    @PostMapping("/conversations/{conversationId}/reports")
    @ResponseStatus(HttpStatus.CREATED)
    public ReportCreated report(@PathVariable @IdOf(PublicIdKind.BUSINESS) long businessId,
                                @RequestHeader(value = "X-User-Id", required = false) String userId,
                                @PathVariable String conversationId, @RequestBody(required = false) ReportRequest body) {
        return service.salonReport(businessId, MessagingController.uid(userId),
                MessagingController.uuid(conversationId), body == null ? null : body.reason());
    }
}
