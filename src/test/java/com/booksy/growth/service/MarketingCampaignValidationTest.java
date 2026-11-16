package com.booksy.growth.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** H-06: an unknown segment or channel is the caller's mistake (400), not a 409 from the DB. */
class MarketingCampaignValidationTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final MarketingCampaignService svc = new MarketingCampaignService(jdbc);

    @Test
    void unknownSegmentIs400AndNothingIsInserted() {
        assertThatThrownBy(() -> svc.create(1L, Map.of("channel", "EMAIL", "segment", "ALL", "name", "n", "body", "b")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400").hasMessageContaining("ALL");
        verify(jdbc, never()).queryForObject(anyString(), any(Class.class), any(Object[].class));
    }

    @Test
    void unknownChannelIs400() {
        assertThatThrownBy(() -> svc.create(1L, Map.of("channel", "PIGEON", "segment", "LAPSED_90D", "name", "n", "body", "b")))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }
}
