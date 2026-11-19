package com.booksy.messaging.service;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.booksy.messaging.dto.MessagingDto.MessageEvent;
import com.booksy.messaging.dto.MessagingDto.MessageView;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * Live push of a new message (FG-W4-04), after the transaction commits so a client that reacts to
 * the event and refetches always sees the row.
 *
 * Two destinations, both authorized in WebSocketConfig: the salon's topic
 * {@code /topic/messages/{businessPublicId}} (hub tokens with CLIENTS_VIEW) and the customer's own
 * user queue {@code /user/queue/messages} (web tokens, resolved to the subscriber's own session).
 * Every message goes to both, so the sender's other tabs and the other team members stay in sync;
 * clients drop a message they already have by its id.
 */
@Component
public class MessageEvents {

    private static final Logger log = LoggerFactory.getLogger(MessageEvents.class);

    private final SimpMessagingTemplate messaging;
    private final PublicIds publicIds;

    public MessageEvents(SimpMessagingTemplate messaging, PublicIds publicIds) {
        this.messaging = messaging;
        this.publicIds = publicIds;
    }

    public void publish(long businessId, long customerUserId, UUID conversationId, MessageView message) {
        MessageEvent event = new MessageEvent(conversationId, message);
        afterCommit(() -> {
            try {
                String biz = publicIds.toPublic(PublicIdKind.BUSINESS, businessId).toString();
                messaging.convertAndSend("/topic/messages/" + biz, event);
                messaging.convertAndSendToUser(String.valueOf(customerUserId), "/queue/messages", event);
            } catch (RuntimeException e) {
                // A failed push must never fail the send: clients fall back to polling.
                log.warn("message push failed: {}", e.getMessage());
            }
        });
    }

    private static void afterCommit(Runnable r) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    r.run();
                }
            });
        } else {
            r.run();
        }
    }
}
