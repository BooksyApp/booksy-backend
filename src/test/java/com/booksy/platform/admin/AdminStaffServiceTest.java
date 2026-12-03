package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.web.server.ResponseStatusException;

class AdminStaffServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AdminStaffService service = new AdminStaffService(jdbc);

    @SuppressWarnings("unchecked")
    @Test
    void pagesAndFiltersAndNeverSelectsPasswordData() {
        when(jdbc.queryForObject(anyString(), eq(Long.class), any(Object[].class))).thenReturn(1L);
        when(jdbc.query(anyString(), any(RowMapper.class), any(Object[].class))).thenReturn(List.of(Map.of("id", "x")));

        Map<String, Object> out = service.list(" Nigar ", 7L, "invited", 2, 500);

        assertThat(out).containsEntry("page", 2).containsEntry("size", 100).containsEntry("total", 1L);
        assertThat((List<?>) out.get("items")).hasSize(1);

        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).query(sql.capture(), any(RowMapper.class), args.capture());
        assertThat(sql.getValue()).doesNotContain("password").contains("s.business_id = ?").contains("LIMIT ? OFFSET ?");
        // 4 search args, businessId, status, then limit and offset
        assertThat(args.getValue()).containsExactly("%nigar%", "%nigar%", "%nigar%", "%nigar%", 7L, "INVITED", 100, 200L);
    }

    @Test
    void unknownStatusIsRejected() {
        assertThatThrownBy(() -> service.list(null, null, "bogus", 0, 25)).isInstanceOf(ResponseStatusException.class);
    }
}
