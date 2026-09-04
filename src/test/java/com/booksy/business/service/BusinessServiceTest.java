package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.business.dto.BranchCreateRequest;
import com.booksy.business.dto.BusinessCreateRequest;
import com.booksy.business.dto.BusinessUpdateRequest;

/** #72: BusinessService now takes typed DTOs; the defaulting / address assembly moved here. */
class BusinessServiceTest {

    private JdbcTemplate jdbc;
    private BusinessService svc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        svc = new BusinessService(jdbc);
        // getBusinessById(...) at the end of the create/update paths
        when(jdbc.queryForList(contains("FROM businesses WHERE id = ?"), anyLong()))
                .thenReturn(List.of(Map.of("id", 5L, "name", "X")));
        when(jdbc.queryForObject(contains("INSERT INTO businesses"), eq(Long.class), any(Object[].class)))
                .thenReturn(5L);
    }

    @Test
    void createDefaultsNameAndFallsBackToCallerHeaderForOwner() {
        var req = new BusinessCreateRequest(null, null, null, "1 St", "Baku", "AZ", "555", null, null);

        svc.createBusiness(req, "  42 ");

        // INSERT args: name, ownerId, category, fullAddress, latitude, longitude, phone
        verify(jdbc).queryForObject(contains("INSERT INTO businesses"), eq(Long.class),
                eq("My Business"), eq(42L), eq(null), eq("1 St, Baku, AZ"), eq(null), eq(null), eq("555"));
        // #113 backfill of users.business_id runs when an owner is resolved
        verify(jdbc).update(contains("UPDATE users SET business_id"), eq(5L), eq(42L));
    }

    @Test
    void updatePassesNullsThroughForCoalesce() {
        svc.updateBusiness(5L, new BusinessUpdateRequest("New name", null, null, null, null, null, null, null, null));

        verify(jdbc).update(contains("UPDATE businesses SET name=COALESCE(?,name)"),
                eq("New name"), eq(null), eq(null), eq(null), eq(null), eq(null),
                eq(null), eq(null), eq(null), eq(5L));
    }

    @Test
    void updateWritesDepositAndCancellationPolicy() {
        svc.updateBusiness(5L, new BusinessUpdateRequest(null, null, null, null, null, null,
                new java.math.BigDecimal("20"), 24, new java.math.BigDecimal("15.00")));

        verify(jdbc).update(contains("deposit_percent=COALESCE(?,deposit_percent)"),
                eq(null), eq(null), eq(null), eq(null), eq(null), eq(null),
                eq(new java.math.BigDecimal("20")), eq(24), eq(new java.math.BigDecimal("15.00")), eq(5L));
    }

    @Test
    void branchDefaultsNameToBranch() {
        when(jdbc.queryForObject(contains("SELECT ?, owner_id, 'BRANCH'"), eq(Long.class), any(Object[].class)))
                .thenReturn(9L);
        when(jdbc.queryForList(contains("FROM businesses WHERE id = ?"), eq(9L)))
                .thenReturn(List.of(Map.of("id", 9L)));

        Map<String, Object> dto = svc.createBranch(5L, new BranchCreateRequest(null, "2 Ave", null, null, null, null, null));

        assertThat(dto).containsEntry("businessId", 5L);
        verify(jdbc).queryForObject(contains("SELECT ?, owner_id, 'BRANCH'"), eq(Long.class),
                eq("Branch"), eq("2 Ave"), eq(null), eq(null), eq(null), eq(5L));
    }
}
