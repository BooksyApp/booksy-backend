package com.booksy.looks.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import com.booksy.platform.storage.ImageStorage;

/** Guideline 1.2: looks of a salon the customer blocked never reach their feed or the weekly top. */
class LooksBlockFilterTest {

    /** Looks i = 0..n-1, look i belongs to salon 100 + i and has weekly bookings weekly[i]. */
    @SuppressWarnings("unchecked")
    private static LooksService serviceWith(int... weekly) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        org.mockito.stubbing.Answer<Object> rows = (InvocationOnMock inv) -> {
            RowMapper<Object> mapper = inv.getArgument(1);
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < weekly.length; i++) {
                ResultSet rs = mock(ResultSet.class);
                when(rs.getObject(anyString(), any(Class.class))).thenReturn(new UUID(0, i + 1));
                when(rs.getInt("weekly")).thenReturn(weekly[i]);
                when(rs.getLong("l_id")).thenReturn((long) i + 1);
                when(rs.getLong("b_id")).thenReturn(100L + i);
                out.add(mapper.mapRow(rs, i));
            }
            return out;
        };
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(rows);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenAnswer(rows);
        return new LooksService(jdbc, mock(ImageStorage.class));
    }

    @SuppressWarnings("unchecked")
    private static int count(Map<String, Object> page) {
        return ((List<Object>) page.get("items")).size();
    }

    @Test
    void feedDropsBlockedSalons() throws Exception {
        LooksService looks = serviceWith(1, 1, 1);
        assertEquals(3, count(looks.feed("trend", null, null, null, 24, null)));
        assertEquals(1, count(looks.feed("trend", null, null, null, 24, null, Set.of(100L, 102L))));
    }

    @Test
    void weeklyTopSkipsABlockedSalon() throws Exception {
        LooksService looks = serviceWith(1, 9, 2);
        assertEquals(new UUID(0, 2).toString(), looks.weeklyTop().get("id"));
        assertEquals(new UUID(0, 3).toString(), looks.weeklyTop(Set.of(101L)).get("id"));
        assertNull(looks.weeklyTop(Set.of(100L, 101L, 102L)));
    }
}
