package com.booksy.invitation;

import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import com.booksy.invitation.api.InvitationApi;

/**
 * #55: lives outside {@code api/} on purpose — ModuleBoundariesTest requires api
 * packages to be plain contract types with no framework annotations.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class InvitationApiImpl implements InvitationApi {

    private final InvitationService invitations;

    @Override
    public Long inviteToBusiness(Long businessId, String email, String name, String invitedByUserId) {
        if (email == null || email.isBlank()) return null;
        try {
            var req = new InvitationCreateRequest(businessId, email.trim(), name, null, null, null, null);
            Object id = invitations.create(req, invitedByUserId, UUID.randomUUID().toString()).get("id");
            return id instanceof Number n ? n.longValue() : null;
        } catch (Exception e) {
            // The staff/client row is already committed. Log and report "no invitation"
            // rather than failing the whole request over a secondary action.
            log.error("Failed to create invitation for business {}", businessId, e);
            return null;
        }
    }
}
