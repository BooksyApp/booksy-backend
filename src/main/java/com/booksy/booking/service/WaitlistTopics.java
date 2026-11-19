package com.booksy.booking.service;

import java.util.Map;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * Live waitlist ping for the salon panel: {@code /topic/waitlist/{businessPublicId}}. The
 * payload carries no personal data ("something changed"), the hub just reloads its list, so the
 * calendar shows a new waiter the moment they join.
 */
@Component
public class WaitlistTopics {

    private final SimpMessagingTemplate messaging;
    private final PublicIds publicIds;

    public WaitlistTopics(SimpMessagingTemplate messaging, PublicIds publicIds) {
        this.messaging = messaging;
        this.publicIds = publicIds;
    }

    /** event: JOINED, OFFERED, BOOKED, LEFT or EXPIRED. Never throws. */
    public void publish(Long businessId, String event) {
        if (businessId == null) return;
        try {
            String biz = publicIds.toPublic(PublicIdKind.BUSINESS, businessId).toString();
            messaging.convertAndSend("/topic/waitlist/" + biz, Map.of("event", event));
        } catch (Exception ignored) {
            // a missed ping only means the panel refreshes on its next load
        }
    }
}
