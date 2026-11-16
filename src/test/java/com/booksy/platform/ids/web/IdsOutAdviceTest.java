package com.booksy.platform.ids.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/** The advice must work when the handler declares a DTO type (Spring serializes by declared type). */
class IdsOutAdviceTest {

    record Svc(Long id, Long businessId, String name) {}

    @RestController
    @IdsOut(PublicIdKind.SERVICE)
    static class Ctl {
        @GetMapping("/list")
        public List<Svc> list() {
            return List.of(new Svc(1L, 4L, "Cut"));
        }

        @GetMapping("/one")
        public Svc one() {
            return new Svc(1L, 4L, "Cut");
        }

        @GetMapping("/ids")
        public List<Long> ids() {
            return List.of(1L);
        }
    }

    private static final UUID S = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID B = UUID.fromString("00000000-0000-4000-8000-0000000000bb");

    private MockMvc mvc() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.toPublicAll(eq(PublicIdKind.SERVICE), any())).thenReturn(Map.of(1L, S));
        when(ids.toPublicAll(eq(PublicIdKind.BUSINESS), any())).thenReturn(Map.of(4L, B));
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        return MockMvcBuilders.standaloneSetup(new Ctl())
                .setControllerAdvice(new IdsOutAdvice(new PublicIdFlipper(ids, om)))
                .setMessageConverters(new MappingJackson2HttpMessageConverter(om))
                .build();
    }

    @Test
    void declaredDtoTypesStillSerializeFlipped() throws Exception {
        MockMvc mvc = mvc();
        mvc.perform(get("/list")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(S.toString()))
                .andExpect(jsonPath("$[0].businessId").value(B.toString()))
                .andExpect(jsonPath("$[0].name").value("Cut"));
        mvc.perform(get("/one")).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(S.toString()));
        mvc.perform(get("/ids")).andExpect(status().isOk()).andExpect(jsonPath("$[0]").value(S.toString()));
    }
}
