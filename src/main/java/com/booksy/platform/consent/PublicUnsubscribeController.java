package com.booksy.platform.consent;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * The page behind the unsubscribe link. A POST (the page asks for one click) so a mail
 * scanner that merely opens the link cannot unsubscribe anybody.
 */
@RestController
@RequestMapping("/api/public/unsubscribe")
public class PublicUnsubscribeController {

    private final UnsubscribeLinks links;
    private final ConsentLogService consentLog;

    public PublicUnsubscribeController(UnsubscribeLinks links, ConsentLogService consentLog) {
        this.links = links;
        this.consentLog = consentLog;
    }

    @PostMapping
    public Map<String, Object> unsubscribe(@RequestBody Map<String, String> body) {
        var claim = links.verify(body == null ? null : body.get("token"))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid unsubscribe link"));
        consentLog.record(null, claim.email(), null, claim.type(), false, null, "unsubscribe_link");
        return Map.of("unsubscribed", true);
    }
}
