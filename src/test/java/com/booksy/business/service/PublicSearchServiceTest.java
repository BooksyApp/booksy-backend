package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;

class PublicSearchServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PublicSearchService search = new PublicSearchService(jdbc, null);

    @Test
    void shortQueriesNeverHitTheDatabase() {
        Map<String, Object> out = search.suggest(" a ", null, 6);
        assertThat(out.get("services")).isEqualTo(List.of());
        assertThat(out.get("salons")).isEqualTo(List.of());
        verify(jdbc, never()).query(anyString(), any(RowCallbackHandler.class), any(Object[].class));
    }

    @Test
    void suggestUsesTheListedSalonRuleEscapesWildcardsAndCaches() {
        search.suggest("50%_off", "az", 50);
        search.suggest("50%_OFF", "AZ", 50); // same key: cached
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc, times(2)).query(sql.capture(), any(RowCallbackHandler.class), args.capture());
        assertThat(sql.getAllValues()).allSatisfy(q -> assertThat(q).contains(PublicStudioService.LISTED_SALON)
                .contains("ESCAPE"));
        assertThat(args.getAllValues().get(0)).containsExactly("%50\\%\\_off%", "AZ", "50\\%\\_off%", 10);
    }

    @Test
    void citiesOnlyFromListedSalonsAndCached() {
        search.cities("az");
        search.cities("AZ");
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc, times(2)).query(sql.capture(), any(RowCallbackHandler.class), any(Object[].class));
        assertThat(sql.getAllValues()).allSatisfy(q -> assertThat(q).contains(PublicStudioService.LISTED_SALON)
                .contains("b.city IS NOT NULL"));
    }
}
