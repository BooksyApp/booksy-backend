package com.booksy.moderation.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.moderation.service.ModerationService;
import com.booksy.moderation.service.ModerationService.BlockView;
import com.booksy.moderation.service.ModerationService.ReportCreated;

/** A customer reports content or blocks its author. Always the caller's own (the user comes from the token). */
@RestController
@RequestMapping("/api/customer")
public class CustomerModerationController {

    private final ModerationService moderation;

    public CustomerModerationController(ModerationService moderation) {
        this.moderation = moderation;
    }

    /** targetType LOOK | STORY | REVIEW | CONVERSATION | SALON; targetId = its public id. */
    public record ReportRequest(String targetType, String targetId, String reason, String note) {}

    @PostMapping("/reports")
    @ResponseStatus(HttpStatus.CREATED)
    public ReportCreated report(Authentication auth, @RequestBody ReportRequest body) {
        return moderation.report(uid(auth), body.targetType(), body.targetId(), body.reason(), body.note());
    }

    /** targetType SALON (targetId = salon id) or USER (targetId = id of a review they wrote). */
    public record BlockRequest(String targetType, String targetId) {}

    @GetMapping("/blocks")
    public List<BlockView> blocks(Authentication auth) {
        return moderation.blocks(uid(auth));
    }

    @PostMapping("/blocks")
    @ResponseStatus(HttpStatus.CREATED)
    public BlockView block(Authentication auth, @RequestBody BlockRequest body) {
        return moderation.block(uid(auth), body.targetType(), body.targetId());
    }

    @DeleteMapping("/blocks/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblock(Authentication auth, @PathVariable String id) {
        moderation.unblock(uid(auth), id);
    }

    @DeleteMapping("/blocks/salons/{salonId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblockSalon(Authentication auth, @PathVariable String salonId) {
        moderation.unblockSalon(uid(auth), salonId);
    }

    private long uid(Authentication auth) {
        return moderation.userId(auth == null ? null : auth.getName());
    }
}
