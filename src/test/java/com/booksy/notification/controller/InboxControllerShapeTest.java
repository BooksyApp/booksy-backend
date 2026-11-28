package com.booksy.notification.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;

import com.booksy.notification.service.SalonPushService;

class InboxControllerShapeTest {

    @SuppressWarnings("unchecked")
    @Test
    void customerInboxIsKeyedByLowerCasedEmailAndCarriesSalonName() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L); row.put("businessId", 9L); row.put("businessName", "Salon A"); row.put("type", "BOOKING_CANCELLED");
        row.put("title", "Rezerv ləğv edildi"); row.put("body", "b"); row.put("data", "{}");
        row.put("createdAt", Timestamp.valueOf("2026-12-01 10:00:00")); row.put("readAt", null);
        when(jdbc.queryForList(anyString(), eq("ana@mail.com"), anyInt())).thenReturn(List.of(row));
        when(jdbc.queryForObject(anyString(), eq(Long.class), eq("ana@mail.com"))).thenReturn(1L);

        var res = new InboxController(jdbc, mock(SalonPushService.class))
                .inbox(new UsernamePasswordAuthenticationToken("Ana@Mail.com", null), 50);

        Map<String, Object> body = res.getBody();
        assertEquals(1L, body.get("unread"));
        Map<String, Object> item = ((List<Map<String, Object>>) body.get("items")).get(0);
        for (String k : List.of("id", "businessId", "businessName", "type", "title", "body", "data", "createdAt", "createdAtInstant"))
            assertNotNull(item.get(k), k);
        assertEquals("Salon A", item.get("businessName"));
    }
}
