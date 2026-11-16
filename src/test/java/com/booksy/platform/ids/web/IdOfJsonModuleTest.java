package com.booksy.platform.ids.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIdNotFoundException;
import com.booksy.platform.ids.api.PublicIds;

class IdOfJsonModuleTest {

    record Body(@IdOf(PublicIdKind.STAFF) Long staffId, @IdOf(PublicIdKind.SERVICE) List<Long> serviceIds,
            @IdOf(PublicIdKind.STAFF) int seat, Long plain) {}

    private static final UUID U = UUID.fromString("3f1c2a7e-9b4d-4c11-8e2f-5a6b7c8d9e01");
    private final PublicIds ids = mock(PublicIds.class);
    private final ObjectMapper om = new ObjectMapper().registerModule(new IdOfJsonModule(ids));

    @Test
    void numbersAndUuidsBothBind() throws Exception {
        when(ids.find(PublicIdKind.STAFF, U)).thenReturn(Optional.of(7L));
        when(ids.find(PublicIdKind.SERVICE, U)).thenReturn(Optional.of(10L));
        Body b = om.readValue("{\"staffId\":\"" + U + "\",\"serviceIds\":[\"" + U + "\",11],\"seat\":\"" + U
                + "\",\"plain\":5}", Body.class);
        assertThat(b.staffId()).isEqualTo(7L);
        assertThat(b.serviceIds()).containsExactly(10L, 11L);
        assertThat(b.seat()).isEqualTo(7);
        assertThat(b.plain()).isEqualTo(5L);
        assertThat(om.readValue("{\"staffId\":42,\"seat\":\"3\"}", Body.class).staffId()).isEqualTo(42L);
    }

    @Test
    void garbageIsRejectedAndUnknownIsNotFound() {
        assertThatThrownBy(() -> om.readValue("{\"staffId\":\"0x11\"}", Body.class)).isInstanceOf(JsonMappingException.class);
        when(ids.find(PublicIdKind.STAFF, U)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> om.readValue("{\"staffId\":\"" + U + "\"}", Body.class))
                .hasRootCauseInstanceOf(PublicIdNotFoundException.class);
    }

    @Test
    void unannotatedLongParsesAsBefore() throws Exception {
        assertThat(om.readValue("{\"plain\":\"12\"}", Body.class).plain()).isEqualTo(12L);
    }
}
