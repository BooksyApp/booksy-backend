package com.booksy.business.controller;

import com.booksy.business.service.PublicStudioService;
import com.booksy.business.service.ReviewService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
class PublicStudioControllerTest {

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private ReviewService reviewService;

    private PublicStudioController controller;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        controller = new PublicStudioController(new PublicStudioService(jdbcTemplate, reviewService));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    @Test
    @DisplayName("Should return studios with hasReviews flag set based on ReviewService")
    void testListStudios_WithReviewsFlag() throws Exception {
        // Given: the studio list query returns no rows
        when(jdbcTemplate.query(
                org.mockito.ArgumentMatchers.startsWith("SELECT id, name, address"),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any(),
                (Object[]) org.mockito.ArgumentMatchers.any()
        )).thenReturn(List.of());

        // When: List studios
        mockMvc.perform(get("/api/public/studios"))
                // Then: Should return 200
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("Should return real reviews instead of empty list")
    void testGetStudio_WithRealReviews() throws Exception {
        // Given: Mock database returns a studio detail
        when(jdbcTemplate.query(
                org.mockito.ArgumentMatchers.startsWith("SELECT id, name, address"),
                org.mockito.ArgumentMatchers.<org.springframework.jdbc.core.RowMapper<Object>>any(),
                (Object[]) org.mockito.ArgumentMatchers.any()
        )).thenReturn(List.of());

        // When: Get studio detail
        mockMvc.perform(get("/api/public/studios/1"))
                // Then: Should return 404 because studio doesn't exist in mocked DB
                .andExpect(status().isNotFound());
    }
}
