package com.booksy.growth.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

class GrowthIdsOutTest {

    private static final UUID CARD = UUID.randomUUID(), CLIENT = UUID.randomUUID(), HOLDER = UUID.randomUUID(),
            SALON = UUID.randomUUID(), USER = UUID.randomUUID();

    private final PublicIds ids = mock(PublicIds.class);

    {
        when(ids.toPublicAll(any(), any())).thenAnswer(inv -> {
            PublicIdKind kind = inv.getArgument(0);
            Map<Long, UUID> out = new HashMap<>();
            for (Object o : (Collection<?>) inv.getArgument(1)) {
                long id = ((Number) o).longValue();
                UUID u = switch (kind) {
                    case LOYALTY_CARD -> CARD;
                    case CLIENT -> CLIENT;
                    case CLIENT_LOYALTY_CARD -> HOLDER;
                    case BUSINESS -> SALON;
                    case USER -> USER;
                    default -> null;
                };
                if (u != null && id > 0) out.put(id, u);
            }
            return out;
        });
    }

    @Test
    void idIsTheHandlersKindAndNestedRowsKeepTheirOwn() {
        Map<String, Object> body = new HashMap<>(Map.of("id", 7L, "business_id", 3,
                "holders", List.of(Map.of("id", 9L, "client_id", 4L))));
        @SuppressWarnings("unchecked")
        Map<String, Object> out = (Map<String, Object>) GrowthIdsOut.flip(ids, body, PublicIdKind.LOYALTY_CARD,
                new String[] {"holders=CLIENT_LOYALTY_CARD"});
        assertThat(out).containsEntry("id", CARD.toString()).containsEntry("business_id", SALON.toString());
        assertThat(out.get("holders")).isEqualTo(List.of(
                Map.of("id", HOLDER.toString(), "client_id", CLIENT.toString())));
        assertThat(body).containsEntry("id", 7L);   // the service's map is not mutated
    }

    @Test
    void bareListOfIdsAndReferralOwnerByType() {
        assertThat(GrowthIdsOut.flip(ids, List.of(5L), PublicIdKind.CLIENT, new String[0]))
                .isEqualTo(List.of(CLIENT.toString()));
        Object universal = GrowthIdsOut.prepare(ids, Map.of("ownerId", 2L, "type", "UNIVERSAL"));
        Object client = GrowthIdsOut.prepare(ids, Map.of("ownerId", 2L, "type", "CLIENT_REFERRAL"));
        assertThat(universal).isEqualTo(Map.of("ownerId", USER.toString(), "type", "UNIVERSAL"));
        assertThat(client).isEqualTo(Map.of("ownerId", CLIENT.toString(), "type", "CLIENT_REFERRAL"));
    }

    @Test
    void bodyIdsAcceptNumberOrUuidAndRejectGarbage() {
        UUID svc = UUID.randomUUID();
        when(ids.resolve(eq(PublicIdKind.SERVICE), eq(svc), eq(1L))).thenReturn(42L);
        when(ids.find(eq(PublicIdKind.MEMBERSHIP), any())).thenReturn(Optional.empty());
        assertThat(GrowthIdsOut.in(ids, PublicIdKind.SERVICE, "12", 1L)).isEqualTo(12L);
        assertThat(GrowthIdsOut.in(ids, PublicIdKind.SERVICE, svc.toString(), 1L)).isEqualTo(42L);
        assertThat(GrowthIdsOut.in(ids, Map.of("serviceIds", List.of(svc.toString(), 3)),
                Map.of("serviceIds", PublicIdKind.SERVICE), 1L)).containsEntry("serviceIds", List.of(42L, 3L));
        assertThatThrownBy(() -> GrowthIdsOut.in(ids, PublicIdKind.SERVICE, "0x2A", 1L))
                .isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> GrowthIdsOut.in(ids, PublicIdKind.MEMBERSHIP, UUID.randomUUID().toString(), null))
                .isInstanceOf(com.booksy.platform.ids.api.PublicIdNotFoundException.class);
    }
}
