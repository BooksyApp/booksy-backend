package com.booksy.growth.lead;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class SalonLeadServiceTest {

    SalonLeadRepository repo = mock(SalonLeadRepository.class);
    SalonLeadMailer mailer = mock(SalonLeadMailer.class);
    SalonLeadService svc;

    @BeforeEach
    void setUp() {
        svc = new SalonLeadService(repo, mailer, 3, "pepper");
    }

    static SalonInterestRequest req(String email, String website) {
        return new SalonInterestRequest("Salon X", "Aysel M", "050 123 45 67", email, "Nizami 12", null, "ANY", "hi",
                "invite-2026-11", website, "az");
    }

    static SalonLead lead(Instant lastSubmitted) {
        return new SalonLead(1, UUID.randomUUID(), "Salon X", "Aysel M", "+994501234567", "a@b.az", "Nizami 12", null,
                "ANY", null, null, "az", "NEW", null, null, "WEB_BOO", lastSubmitted, lastSubmitted, lastSubmitted);
    }

    @Test
    void newLeadIsStoredAndBothMailsQueued() {
        SalonLead l = lead(Instant.now());
        when(repo.findByEmail(anyString())).thenReturn(Optional.empty());
        when(repo.insert(any(), eq("+994501234567"), eq("az"), anyString(), anyString())).thenReturn(l);
        assertTrue(svc.submit(req("a@b.az", null), "1.2.3.4", "WEB_BOO"));
        verify(mailer).notifyTeam(l);
        verify(mailer).autoReply(l);
    }

    @Test
    void honeypotIsDroppedWithoutStorage() {
        assertFalse(svc.submit(req("a@b.az", "http://spam"), "1.2.3.4", "WEB_BOO"));
        verify(repo, never()).insert(any(), any(), any(), any(), any());
        verify(mailer, never()).notifyTeam(any());
    }

    @Test
    void sameEmailWithin24hUpdatesSilently() {
        SalonLead l = lead(Instant.now().minusSeconds(3600));
        when(repo.findByEmail(anyString())).thenReturn(Optional.of(l));
        assertTrue(svc.submit(req("a@b.az", null), "1.2.3.4", "WEB_BOO"));
        verify(repo).touch(eq(1L), any(), eq("+994501234567"), eq("az"));
        verify(repo, never()).insert(any(), any(), any(), any(), any());
        verify(mailer, never()).notifyTeam(any());
        verify(mailer, never()).autoReply(any());
    }

    @Test
    void sameEmailAfter24hRefreshesAndNotifiesTeamAgain() {
        SalonLead l = lead(Instant.now().minusSeconds(3 * 86400));
        when(repo.findByEmail(anyString())).thenReturn(Optional.of(l));
        when(repo.findByPublicId(l.publicId())).thenReturn(Optional.of(l));
        svc.submit(req("a@b.az", null), "1.2.3.4", "WEB_BOO");
        verify(repo, never()).insert(any(), any(), any(), any(), any());
        verify(mailer).notifyTeam(l);
    }

    @Test
    void perIpHourlyLimitGives429() {
        when(repo.findByEmail(anyString())).thenReturn(Optional.empty());
        when(repo.insert(any(), any(), any(), any(), any())).thenReturn(lead(Instant.now()));
        for (int i = 0; i < 3; i++) svc.submit(req("a" + i + "@b.az", null), "9.9.9.9", "WEB_BOO");
        var ex = assertThrows(ResponseStatusException.class, () -> svc.submit(req("z@b.az", null), "9.9.9.9", "WEB_BOO"));
        assertEquals(429, ex.getStatusCode().value());
        // another IP is unaffected
        assertTrue(svc.submit(req("y@b.az", null), "8.8.8.8", "WEB_BOO"));
    }

    @Test
    void phoneFormats() {
        assertEquals("+994501234567", SalonLeadService.normalisePhone("050 123 45 67"));
        assertEquals("+994501234567", SalonLeadService.normalisePhone("+994 50 123 45 67"));
        assertThrows(ResponseStatusException.class, () -> SalonLeadService.normalisePhone("12345"));
        assertThrows(ResponseStatusException.class, () -> SalonLeadService.normalisePhone(null));
    }

    @Test
    void badStatusRejected() {
        assertThrows(ResponseStatusException.class, () -> svc.update(UUID.randomUUID(), "WRONG", null, false));
    }

    private static <T> T eq(T v) {
        return org.mockito.ArgumentMatchers.eq(v);
    }
}
