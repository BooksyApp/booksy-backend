package com.booksy.booking.service;

import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import com.booksy.booking.model.Appointment;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * The live-calendar push, in one place. UUID phase 2: topics are keyed by PUBLIC ids —
 * {@code /topic/appointments/{businessPublicId}} and {@code .../staff/{staffPublicId}} — and the
 * payload's id fields serialize as public UUIDs (@IdOf on Appointment). WebSocketConfig resolves
 * the same UUIDs when authorizing SUBSCRIBE.
 */
@Component
public class AppointmentTopics {

    private final SimpMessagingTemplate messaging;
    private final PublicIds publicIds;

    public AppointmentTopics(SimpMessagingTemplate messaging, PublicIds publicIds) {
        this.messaging = messaging;
        this.publicIds = publicIds;
    }

    public void publish(Appointment appt) {
        if (appt == null) return;
        String biz = publicIds.toPublic(PublicIdKind.BUSINESS, appt.getBusinessId()).toString();
        messaging.convertAndSend("/topic/appointments/" + biz, appt);
        if (appt.getStaffId() > 0) {
            String staff = publicIds.toPublic(PublicIdKind.STAFF, appt.getStaffId()).toString();
            messaging.convertAndSend("/topic/appointments/" + biz + "/staff/" + staff, appt);
        }
    }

    /** Unit tests build services without Spring: same pushes on the legacy numeric topics. */
    public static void legacy(SimpMessagingTemplate messaging, Appointment appt) {
        messaging.convertAndSend("/topic/appointments/" + appt.getBusinessId(), appt);
        messaging.convertAndSend("/topic/appointments/" + appt.getBusinessId() + "/staff/" + appt.getStaffId(), appt);
    }
}
