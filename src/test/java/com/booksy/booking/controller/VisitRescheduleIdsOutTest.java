package com.booksy.booking.controller;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.platform.ids.web.IdsOutAdvice;
import com.booksy.platform.ids.web.PublicIdFlipper;

/** Owner PUT /api/bookings/visit/{id}/reschedule must serialise public service/staff ids (no ID-LEAK). */
class VisitRescheduleIdsOutTest {

    @Test
    void ownerVisitRescheduleDeclaresIdsOut() throws Exception {
        var m = BookingController.class.getMethod("rescheduleVisit", UUID.class,
                com.booksy.booking.dto.BasketRequests.Move.class);
        IdsOut spec = m.getAnnotation(IdsOut.class);
        assertNotNull(spec);
        assertEquals(PublicIdKind.APPOINTMENT, spec.value());
    }

    @RestController
    static class Shape {
        @IdsOut(PublicIdKind.APPOINTMENT)
        @PutMapping("/x")
        public Map<String, Object> x() {
            return Map.of("visitId", "v", "items", List.of(Map.of("id", "already-public", "serviceId", 7L, "staffId", 3L)));
        }
    }

    @Test
    void itemsServiceIdIsFlippedToPublicId() throws Exception {
        UUID svc = UUID.fromString("00000000-0000-4000-8000-000000000007");
        UUID staff = UUID.fromString("00000000-0000-4000-8000-000000000003");
        PublicIds ids = mock(PublicIds.class);
        when(ids.toPublicAll(eq(PublicIdKind.SERVICE), any())).thenReturn(Map.of(7L, svc));
        when(ids.toPublicAll(eq(PublicIdKind.STAFF), any())).thenReturn(Map.of(3L, staff));
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Shape())
                .setControllerAdvice(new IdsOutAdvice(new PublicIdFlipper(ids, om)))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(om)).build();
        mvc.perform(put("/x")).andExpect(jsonPath("$.items[0].serviceId").value(svc.toString()))
                .andExpect(jsonPath("$.items[0].staffId").value(staff.toString()))
                .andExpect(jsonPath("$.items[0].id").value("already-public"));
    }
}
