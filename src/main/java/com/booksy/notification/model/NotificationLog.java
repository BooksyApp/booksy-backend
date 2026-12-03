package com.booksy.notification.model;

import java.time.LocalDateTime;

import jakarta.persistence.*;

import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Entity
@Table(name = "notification_log")
@Getter
@Setter
@NoArgsConstructor
public class NotificationLog {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.NOTIFICATION_LOG) // JSON: public UUID
    private Long id;

    /**
     * UUID migration (V147): the opaque id clients will see. Read-only — the database
     * default assigns it and Hibernate reads it back after insert. Not serialized yet
     * (phase 2 flips responses to it).
     */
    @jakarta.persistence.Column(name = "public_id", insertable = false, updatable = false)
    @org.hibernate.annotations.Generated
    @com.fasterxml.jackson.annotation.JsonIgnore
    private java.util.UUID publicId;

    @Column(name = "booking_id")
    @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT) // JSON: public UUID
    private Long bookingId;

    @Column(name = "recipient_email")
    private String recipientEmail;

    // #214: vestigial — delivery is email-only, nothing populates this any more.
    // The column is kept (dropping it needs a migration) but is always null on new rows.
    @Column(name = "recipient_phone")
    private String recipientPhone;

    @Column(name = "type", nullable = false)
    private String type;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "subject")
    private String subject;

    @Column(name = "body", columnDefinition = "TEXT")
    private String body;

    @Column(name = "error_message")
    private String errorMessage;

    @Column(name = "created_at")
    private LocalDateTime createdAt;

    // #212: delivery attempts so far (0 until the first send). The retry job stops at a cap.
    @Column(name = "attempts", nullable = false)
    private int attempts = 0;

    /** "test_sink" (went to Mailpit), "test_suppressed" (test account, no sink: not sent), null = real SMTP. */
    @Column(name = "routed_to")
    private String routedTo;

    /** EMAIL (default) or PUSH: the channel this notification went out on (V435). */
    @Column(name = "channel", nullable = false)
    private String channel = "EMAIL";

    @PrePersist
    public void prePersist() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now();
        }
    }
}
