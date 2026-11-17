package com.booksy.platform.ids;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.booksy.platform.ids.api.InboundIds;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIdNotFoundException;
import com.booksy.platform.ids.api.PublicIds;

class InboundIdsTest {

    private static final UUID STAFF = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID APPT = UUID.fromString("00000000-0000-4000-8000-000000000009");

    @Test
    @SuppressWarnings("unchecked")
    void uuidReferencesBecomeInternalIdsAtAnyDepthOthersUntouched() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.find(any(), any())).thenReturn(Optional.empty());
        when(ids.find(PublicIdKind.STAFF, STAFF)).thenReturn(Optional.of(7L));
        when(ids.find(PublicIdKind.APPOINTMENT, APPT)).thenReturn(Optional.of(9L));
        Map<String, Object> body = Map.of(
                "staffId", STAFF.toString(),
                "appointmentIds", List.of(APPT.toString()),
                "tips", List.of(Map.of("staffId", STAFF.toString(), "amount", 5)),
                "clientId", 12,
                "notes", STAFF.toString());
        Map<String, Object> out = InboundIds.normalize(ids, body, Map.of());
        assertThat(out.get("staffId")).isEqualTo(7L);
        assertThat(out.get("appointmentIds")).isEqualTo(List.of(9L));
        assertThat(((List<Map<String, Object>>) out.get("tips")).get(0)).containsEntry("staffId", 7L).containsEntry("amount", 5);
        assertThat(out.get("clientId")).isEqualTo(12);
        assertThat(out.get("notes")).isEqualTo(STAFF.toString()); // not an id key
        assertThatThrownBy(() -> InboundIds.normalize(ids, Map.of("staffId", UUID.randomUUID().toString()), Map.of()))
                .isInstanceOf(PublicIdNotFoundException.class);
    }
}
