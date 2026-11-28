package com.booksy.looks.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.booksy.looks.service.LooksService;
import com.booksy.platform.storage.ImageStorage;

/** m-19: GET /api/public/looks/weekly-top is a Look, or 200 {@code null} when no look was booked. */
class PublicLooksWeeklyTopTest {

    /** A JdbcTemplate that "returns" looks with the given weekly booking counts (newest first). */
    @SuppressWarnings("unchecked")
    private static LooksService serviceWith(int... weekly) throws Exception {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(inv -> {
            RowMapper<Object> mapper = inv.getArgument(1);
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < weekly.length; i++) {
                ResultSet rs = mock(ResultSet.class);
                UUID id = new UUID(0, i + 1);
                when(rs.getObject(anyString(), any(Class.class))).thenReturn(id);
                when(rs.getInt("weekly")).thenReturn(weekly[i]);
                when(rs.getLong("l_id")).thenReturn((long) i + 1);
                when(rs.getString("title")).thenReturn("Look " + (i + 1));
                out.add(mapper.mapRow(rs, i));
            }
            return out;
        });
        return new LooksService(jdbc, mock(ImageStorage.class));
    }

    @Test
    void picksTheMostBookedLook() throws Exception {
        Map<String, Object> top = serviceWith(1, 5, 2).weeklyTop();
        assertEquals(new UUID(0, 2).toString(), top.get("id"));
        assertEquals(5, top.get("weeklyBookings"));
    }

    @Test
    void noBookedLookIsNullNotAnError() throws Exception {
        assertNull(serviceWith(0, 0).weeklyTop());
        assertNull(serviceWith().weeklyTop());
    }

    @Test
    void httpIs200WithALookOrJsonNull() throws Exception {
        MockMvc ok = MockMvcBuilders.standaloneSetup(new PublicLooksController(serviceWith(0, 3))).build();
        ok.perform(get("/api/public/looks/weekly-top")).andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(new UUID(0, 2).toString()));

        MockMvc none = MockMvcBuilders.standaloneSetup(new PublicLooksController(serviceWith())).build();
        none.perform(get("/api/public/looks/weekly-top")).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("application/json"))
                .andExpect(content().string("null"));
    }
}
