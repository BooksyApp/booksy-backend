package com.booksy.platform.ids.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

class IdOfJsonSerializationTest {

    private static final UUID STAFF = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID SVC = UUID.fromString("00000000-0000-4000-8000-000000000003");

    record Row(@IdOf(PublicIdKind.STAFF) long staffId, @IdOf(PublicIdKind.CLIENT) Long clientId,
            @IdOf(PublicIdKind.SERVICE) List<Long> serviceIds, int price) {}

    static class Entity {
        @IdOf(PublicIdKind.STAFF)
        private long staffId = 7;

        public long getStaffId() {
            return staffId;
        }
    }

    @SuppressWarnings("unchecked")
    private ObjectMapper mapper() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.toPublic(PublicIdKind.STAFF, 7L)).thenReturn(STAFF);
        when(ids.toPublicAll(eq(PublicIdKind.SERVICE), any())).thenReturn(Map.of(3L, SVC));
        ObjectProvider<PublicIds> p = mock(ObjectProvider.class);
        when(p.getObject()).thenReturn(ids);
        return new ObjectMapper().registerModule(new IdOfJsonSerialization().idOfSerializationModule(p));
    }

    @Test
    void annotatedIdsAreWrittenAsPublicUuids() throws Exception {
        String json = mapper().writeValueAsString(new Row(7, null, List.of(3L), 25));
        assertThat(json).isEqualTo("{\"staffId\":\"" + STAFF + "\",\"clientId\":null,\"serviceIds\":[\"" + SVC
                + "\"],\"price\":25}");
        assertThat(mapper().writeValueAsString(new Entity())).isEqualTo("{\"staffId\":\"" + STAFF + "\"}");
    }
}
