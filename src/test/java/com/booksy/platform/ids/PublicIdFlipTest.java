package com.booksy.platform.ids;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.booksy.platform.ids.api.PublicIdFlip;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

class PublicIdFlipTest {

    private static final UUID S1 = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID C9 = UUID.fromString("00000000-0000-4000-8000-000000000009");
    private static final UUID T7 = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID T8 = UUID.fromString("00000000-0000-4000-8000-000000000008");

    @Test
    @SuppressWarnings("unchecked")
    void flipsNumbersSnakeAndCamelListsAndNestedWithOneQueryPerKind() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.toPublicAll(eq(PublicIdKind.SALE), any())).thenReturn(Map.of(1L, S1));
        when(ids.toPublicAll(eq(PublicIdKind.CLIENT), any())).thenReturn(Map.of(9L, C9));
        when(ids.toPublicAll(eq(PublicIdKind.STAFF), any())).thenReturn(Map.of(7L, T7, 8L, T8));

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 1L);
        row.put("client_id", 9);
        row.put("staffIds", List.of(7L, 8L));
        row.put("price", 25);
        row.put("items", List.of(new HashMap<>(Map.of("staffId", 7L))));
        row.put("noteId", null);

        List<Map<String, Object>> out = PublicIdFlip.flip(ids, List.of(row), Map.of(
                "id", PublicIdKind.SALE, "clientId", PublicIdKind.CLIENT, "staffIds", PublicIdKind.STAFF,
                "staffId", PublicIdKind.STAFF, "noteId", PublicIdKind.CLIENT_NOTE));

        Map<String, Object> r = out.get(0);
        assertThat(r.get("id")).isEqualTo(S1.toString());
        assertThat(r.get("client_id")).isEqualTo(C9.toString());
        assertThat(r.get("staffIds")).isEqualTo(List.of(T7.toString(), T8.toString()));
        assertThat(r.get("price")).isEqualTo(25);
        assertThat(((List<Map<String, Object>>) r.get("items")).get(0).get("staffId")).isEqualTo(T7.toString());
        assertThat(r).containsEntry("noteId", null);
        assertThat(row.get("id")).isEqualTo(1L); // the input map is not mutated
        verify(ids, times(1)).toPublicAll(eq(PublicIdKind.STAFF), any());
    }

    @Test
    void unknownIdBecomesNull() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.toPublicAll(any(), any())).thenReturn(Map.of());
        Map<String, Object> out = PublicIdFlip.flip(ids, Map.of("id", 5L), Map.of("id", PublicIdKind.SALE));
        assertThat(out.get("id")).isNull();
    }

    record SvcDto(Long id, Long businessId, List<Long> staffIds, java.time.LocalDate since, String name) {}

    @Test
    @SuppressWarnings("unchecked")
    void wellKnownKeysAndRecordsThroughTheFlipper() {
        PublicIds ids = mock(PublicIds.class);
        UUID b = UUID.fromString("00000000-0000-4000-8000-0000000000bb");
        when(ids.toPublicAll(eq(PublicIdKind.SERVICE), any())).thenReturn(Map.of(1L, S1));
        when(ids.toPublicAll(eq(PublicIdKind.BUSINESS), any())).thenReturn(Map.of(4L, b));
        when(ids.toPublicAll(eq(PublicIdKind.STAFF), any())).thenReturn(Map.of(7L, T7));
        com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper()
                .findAndRegisterModules().disable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        com.booksy.platform.ids.web.PublicIdFlipper flipper = new com.booksy.platform.ids.web.PublicIdFlipper(ids, om);

        List<Map<String, Object>> out = flipper.flip(
                List.of(new SvcDto(1L, 4L, List.of(7L), java.time.LocalDate.of(2026, 11, 16), "Cut")), PublicIdKind.SERVICE);

        Map<String, Object> r = out.get(0);
        assertThat(r.get("id")).isEqualTo(S1.toString());
        assertThat(r.get("businessId")).isEqualTo(b.toString());
        assertThat(r.get("staffIds")).isEqualTo(List.of(T7.toString()));
        assertThat(r.get("since")).isEqualTo("2026-11-16");
        assertThat(r.get("name")).isEqualTo("Cut");
    }

    @Test
    void idIsNeverDefaulted() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.toPublicAll(any(), any())).thenReturn(Map.of());
        Map<String, Object> out = PublicIdFlip.flip(ids, new HashMap<>(Map.of("id", 5L, "name", "x")), (PublicIdKind) null);
        assertThat(out.get("id")).isEqualTo(5L);
    }

    @Test
    @SuppressWarnings("unchecked")
    void idIsRootOnlyUnlessNested() {
        PublicIds ids = mock(PublicIds.class);
        UUID st = UUID.fromString("00000000-0000-4000-8000-0000000000aa");
        when(ids.toPublicAll(eq(PublicIdKind.SALE), any())).thenReturn(Map.of(1L, S1));
        when(ids.toPublicAll(eq(PublicIdKind.STAFF), any())).thenReturn(Map.of(2L, st));
        Map<String, Object> sale = new LinkedHashMap<>();
        sale.put("id", 1L);
        sale.put("items", List.of(new HashMap<>(Map.of("id", 2L))));
        sale.put("staff", List.of(new HashMap<>(Map.of("id", 2L))));
        Map<String, Object> out = PublicIdFlip.flip(ids, sale, PublicIdKind.SALE, Map.of(), Map.of("staff", PublicIdKind.STAFF));
        assertThat(out.get("id")).isEqualTo(S1.toString());
        assertThat(((List<Map<String, Object>>) out.get("items")).get(0).get("id")).isEqualTo(2L);   // not a sale: untouched
        assertThat(((List<Map<String, Object>>) out.get("staff")).get(0).get("id")).isEqualTo(st.toString());
    }
}
