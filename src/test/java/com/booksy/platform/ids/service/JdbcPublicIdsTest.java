package com.booksy.platform.ids.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCreator;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.jdbc.core.RowCallbackHandler;

import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIdNotFoundException;

class JdbcPublicIdsTest {

    private static final long SALON = 42L;
    private static final long OTHER_SALON = 99L;
    private static final UUID STAFF_7 = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID FOREIGN_STAFF = UUID.fromString("00000000-0000-4000-8000-000000000008");
    private static final UUID MISSING = UUID.fromString("00000000-0000-4000-8000-0000000000ff");
    private static final UUID SALON_UUID = UUID.fromString("00000000-0000-4000-8000-000000000042");

    private JdbcTemplate jdbc;
    private JdbcPublicIds ids;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        ids = new JdbcPublicIds(jdbc);
        doReturn(new JdbcPublicIds.Row(7, SALON)).when(jdbc)
                .query(contains("FROM staff WHERE public_id"), any(ResultSetExtractor.class), eq(STAFF_7));
        doReturn(new JdbcPublicIds.Row(8, OTHER_SALON)).when(jdbc)
                .query(contains("FROM staff WHERE public_id"), any(ResultSetExtractor.class), eq(FOREIGN_STAFF));
        doReturn(new JdbcPublicIds.Row(SALON, SALON)).when(jdbc)
                .query(contains("FROM businesses WHERE public_id"), any(ResultSetExtractor.class), eq(SALON_UUID));
    }

    @Test
    @DisplayName("own row resolves to its internal id")
    void resolvesOwn() {
        assertThat(ids.resolve(PublicIdKind.STAFF, STAFF_7, SALON)).isEqualTo(7L);
    }

    @Test
    @DisplayName("another salon's row is a 404, exactly like a missing one (no cross-tenant enumeration)")
    void foreignAndMissingAreNotFound() {
        assertThatThrownBy(() -> ids.resolve(PublicIdKind.STAFF, FOREIGN_STAFF, SALON))
                .isInstanceOf(PublicIdNotFoundException.class);
        assertThatThrownBy(() -> ids.resolve(PublicIdKind.STAFF, MISSING, SALON))
                .isInstanceOf(PublicIdNotFoundException.class);
    }

    @Test
    @DisplayName("positive lookups are cached; a miss is retried (a just-created row must resolve)")
    void caching() {
        ids.resolve(PublicIdKind.STAFF, STAFF_7, SALON);
        ids.resolve(PublicIdKind.STAFF, STAFF_7, SALON);
        verify(jdbc, times(1)).query(contains("FROM staff WHERE public_id"), any(ResultSetExtractor.class), eq(STAFF_7));
        assertThat(ids.find(PublicIdKind.STAFF, MISSING)).isEmpty();
        assertThat(ids.find(PublicIdKind.STAFF, MISSING)).isEmpty();
        verify(jdbc, times(2)).query(contains("FROM staff WHERE public_id"), any(ResultSetExtractor.class), eq(MISSING));
    }

    @Test
    @DisplayName("businesses resolve by their own id; a non-tenant kind cannot be resolved tenant-scoped")
    void businessAndUnscoped() {
        assertThat(ids.resolveBusiness(SALON_UUID)).isEqualTo(SALON);
        assertThat(ids.resolve(PublicIdKind.BUSINESS, SALON_UUID, SALON)).isEqualTo(SALON);
        assertThatThrownBy(() -> ids.resolve(PublicIdKind.BUSINESS, SALON_UUID, OTHER_SALON))
                .isInstanceOf(PublicIdNotFoundException.class);
        assertThatThrownBy(() -> ids.resolveBusiness(MISSING)).isInstanceOf(PublicIdNotFoundException.class);
        assertThatThrownBy(() -> ids.resolve(PublicIdKind.USER, STAFF_7, SALON))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("resolveRef: dual input — number passes through, UUID resolves, garbage is rejected")
    void resolveRef() {
        assertThat(ids.resolveRef(PublicIdKind.STAFF, "7", SALON)).isEqualTo(7L);
        assertThat(ids.resolveRef(PublicIdKind.STAFF, STAFF_7.toString(), SALON)).isEqualTo(7L);
        assertThatThrownBy(() -> ids.resolveRef(PublicIdKind.STAFF, "0x7", SALON))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ids.resolveRef(PublicIdKind.STAFF, FOREIGN_STAFF.toString(), SALON))
                .isInstanceOf(PublicIdNotFoundException.class);
    }

    @Test
    @DisplayName("resolveAll is one tenant-scoped query and fails if any id is missing or foreign")
    void resolveAll() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getObject(1, UUID.class)).thenReturn(STAFF_7);
        when(rs.getLong(2)).thenReturn(7L);
        doAnswer(inv -> {
            ((RowCallbackHandler) inv.getArgument(1)).processRow(rs);
            return null;
        }).when(jdbc).query(any(PreparedStatementCreator.class), any(RowCallbackHandler.class));

        Map<UUID, Long> one = ids.resolveAll(PublicIdKind.STAFF, List.of(STAFF_7), SALON);
        assertThat(one).containsEntry(STAFF_7, 7L);
        assertThatThrownBy(() -> ids.resolveAll(PublicIdKind.STAFF, List.of(STAFF_7, FOREIGN_STAFF), SALON))
                .isInstanceOf(PublicIdNotFoundException.class);
        assertThat(ids.resolveAll(PublicIdKind.STAFF, List.of(), SALON)).isEmpty();
    }

    @Test
    @DisplayName("readRow: the tenant column may be int4 (clients) or int8; NULL stays null")
    void readRowHandlesInt4Int8AndNull() throws Exception {
        // int4 column: the driver's getObject(.., Long.class) throws, getLong works
        ResultSet int4 = mock(ResultSet.class);
        when(int4.next()).thenReturn(true);
        when(int4.getLong(1)).thenReturn(311L);
        when(int4.getLong(2)).thenReturn(42L);
        when(int4.getObject(2, Long.class)).thenThrow(new java.sql.SQLException("Cannot convert int4 to Long"));
        assertThat(JdbcPublicIds.readRow(int4)).isEqualTo(new JdbcPublicIds.Row(311, 42L));

        ResultSet int8 = mock(ResultSet.class);
        when(int8.next()).thenReturn(true);
        when(int8.getLong(1)).thenReturn(7L);
        when(int8.getLong(2)).thenReturn(5_000_000_000L);
        assertThat(JdbcPublicIds.readRow(int8)).isEqualTo(new JdbcPublicIds.Row(7, 5_000_000_000L));

        ResultSet unscoped = mock(ResultSet.class);
        when(unscoped.next()).thenReturn(true);
        when(unscoped.getLong(1)).thenReturn(9L);
        when(unscoped.getLong(2)).thenReturn(0L);
        when(unscoped.wasNull()).thenReturn(true);
        assertThat(JdbcPublicIds.readRow(unscoped).tenant()).isNull();

        ResultSet empty = mock(ResultSet.class);
        assertThat(JdbcPublicIds.readRow(empty)).isNull();
    }
}
