package com.booksy.subscription.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** A promotion package that a salon bought cannot be deleted (409); an unused one is hard-deleted. */
class BillingCatalogDeletePackageTest {

    private static final UUID ID = UUID.randomUUID();

    private JdbcTemplate jdbcWithPackage(int purchases) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Map<String, Object> row = Map.of("id", 7L, "public_id", ID, "country_code", "AZ", "name_az", "Test",
                "days", 7, "price", 5, "currency", "AZN", "active", false, "sort_order", 0);
        when(jdbc.queryForList(any(String.class), eq(ID))).thenReturn(List.of(row));
        when(jdbc.queryForObject(any(String.class), eq(Integer.class), anyLong())).thenReturn(purchases);
        return jdbc;
    }

    @Test
    void refusesWith409WhenASalonBoughtIt() {
        JdbcTemplate jdbc = jdbcWithPackage(2);
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> new BillingCatalogService(jdbc).deletePromotionPackage(ID));
        assertEquals(HttpStatus.CONFLICT, e.getStatusCode());
        verify(jdbc, never()).update(any(String.class), anyLong());
    }

    @Test
    void deletesAnUnusedPackageAndReturnsItForTheAudit() {
        JdbcTemplate jdbc = jdbcWithPackage(0);
        Map<String, Object> gone = new BillingCatalogService(jdbc).deletePromotionPackage(ID);
        assertEquals("Test", gone.get("nameAz"));
        verify(jdbc).update("DELETE FROM promotion_packages WHERE id = ?", 7L);
    }
}
