package com.booksy.platform.ids.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIdNotFoundException;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.platform.web.GlobalExceptionHandler;

/** Phase 1 dual input: {businessId} binds a number or the salon's public UUID, nothing else. */
class BusinessIdBinderAdviceTest {

    private static final UUID SALON_UUID = UUID.fromString("0b6f3c1e-2a4d-4e5f-9a8b-7c6d5e4f3a2b");

    @RestController
    static class Probe {
        @GetMapping("/t/business/{businessId}")
        String path(@PathVariable("businessId") Long businessId) {
            return "id=" + businessId;
        }

        @GetMapping("/t/q")
        String query(@RequestParam(name = "businessId", required = false) Long businessId) {
            return "id=" + businessId;
        }

        @GetMapping("/t/int/business/{businessId}")
        String asInt(@PathVariable("businessId") int businessId) {
            return "int=" + businessId;
        }

        @GetMapping("/t/other/{id}")
        String other(@PathVariable("id") Long id) {
            return "id=" + id;
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.resolveBusiness(any())).thenAnswer(inv -> {
            UUID u = inv.getArgument(0);
            if (SALON_UUID.equals(u)) return 42L;
            throw new PublicIdNotFoundException(PublicIdKind.BUSINESS, u);
        });
        mvc = MockMvcBuilders.standaloneSetup(new Probe())
                .setControllerAdvice(new BusinessIdBinderAdvice(ids), new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("numeric id still works (no behaviour change for today's clients)")
    void numeric() throws Exception {
        mvc.perform(get("/t/business/42")).andExpect(status().isOk()).andExpect(content().string("id=42"));
        mvc.perform(get("/t/q").param("businessId", "42")).andExpect(content().string("id=42"));
        mvc.perform(get("/t/q")).andExpect(content().string("id=null"));
    }

    @Test
    @DisplayName("public UUID resolves to the internal id, in path and query")
    void uuid() throws Exception {
        mvc.perform(get("/t/business/" + SALON_UUID)).andExpect(status().isOk()).andExpect(content().string("id=42"));
        mvc.perform(get("/t/business/" + SALON_UUID.toString().toUpperCase())).andExpect(content().string("id=42"));
        mvc.perform(get("/t/q").param("businessId", SALON_UUID.toString())).andExpect(content().string("id=42"));
        mvc.perform(get("/t/int/business/" + SALON_UUID)).andExpect(status().isOk()).andExpect(content().string("int=42"));
        mvc.perform(get("/t/int/business/42")).andExpect(content().string("int=42"));
        mvc.perform(get("/t/int/business/0x2A")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("unknown UUID → 404; garbage, 0x2A, #2A, +42 and non-canonical UUIDs → 400")
    void rejects() throws Exception {
        mvc.perform(get("/t/business/" + UUID.randomUUID())).andExpect(status().isNotFound());
        for (String bad : new String[] {"abc", "0x2A", "+42", "1-2-3-4-5", "42abc"}) {
            mvc.perform(get("/t/business/" + bad)).andExpect(status().isBadRequest());
        }
        mvc.perform(get("/t/q").param("businessId", "0x2A")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("only parameters named businessId are affected")
    void otherParamsUntouched() throws Exception {
        mvc.perform(get("/t/other/7")).andExpect(content().string("id=7"));
    }
}
