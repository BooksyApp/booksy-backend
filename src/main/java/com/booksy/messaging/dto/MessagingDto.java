package com.booksy.messaging.dto;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Wire shapes for FG-W4-04. Only public UUIDs and display fields leave the server: no internal
 * thread, message or user ids, so a response can never be used to walk to another row.
 */
public final class MessagingDto {

    private MessagingDto() {
    }

    /** One line in the customer's list. */
    public record ConversationSummary(UUID conversationId, String salonName, int unread, LocalDateTime lastMessageAt) {
        /** M-13: {@code lastMessageAt} as an absolute instant (ends in Z). Clients read this one. */
        @com.fasterxml.jackson.annotation.JsonProperty("lastMessageAtInstant")
        public String lastMessageAtInstant() {
            return com.booksy.platform.web.WireTime.instant(lastMessageAt);
        }
    }

    /** One line in the salon's inbox. */
    public record SalonConversationSummary(UUID conversationId, String customerName, String customerEmail,
                                           int unread, LocalDateTime lastMessageAt) {
        /** M-13: {@code lastMessageAt} as an absolute instant (ends in Z). Clients read this one. */
        @com.fasterxml.jackson.annotation.JsonProperty("lastMessageAtInstant")
        public String lastMessageAtInstant() {
            return com.booksy.platform.web.WireTime.instant(lastMessageAt);
        }
    }

    /**
     * The customer's view of one thread. {@code canSend} is false when the salon has blocked them
     * or they blocked the salon ({@code blockedByMe}, Guideline 1.2).
     */
    public record ConversationThread(UUID conversationId, String salonName, boolean canSend,
                                     List<MessageView> messages, UUID salonId, boolean blockedByMe) {
    }

    /** The salon's view of one thread. */
    public record SalonConversationThread(UUID conversationId, String customerName, String customerEmail,
                                          List<MessageView> messages) {
    }

    /** One message. {@code fromSalon} tells the two sides apart; each client works out "mine" itself. */
    public record MessageView(UUID messageId, boolean fromSalon, String body, LocalDateTime sentAt) {
        /** M-13: {@code sentAt} as an absolute instant (ends in Z). Clients read this one. */
        @com.fasterxml.jackson.annotation.JsonProperty("sentAtInstant")
        public String sentAtInstant() {
            return com.booksy.platform.web.WireTime.instant(sentAt);
        }
    }

    /** Pushed over STOMP when a message is sent: which thread, and the message itself. */
    public record MessageEvent(UUID conversationId, MessageView message) {
    }

    public record SendMessageRequest(String body) {
    }

    public record ReportRequest(String reason) {
    }

    public record ReportCreated(UUID reportId) {
    }

    /** Read-only row for the back office. */
    public record AdminReportView(UUID reportId, UUID conversationId, String salonName, String reporterSide,
                                  String reason, LocalDateTime createdAt) {
    }
}
