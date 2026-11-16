package com.booksy.platform.ids.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;
import com.booksy.platform.web.GlobalExceptionHandler;

/** Phase 1 dual input for every {@code @IdOf} id: number or public UUID, nothing else. */
class IdOfArgumentResolverTest {

    private static final UUID CLIENT_UUID = UUID.fromString("0b6f3c1e-2a4d-4e5f-9a8b-7c6d5e4f3a2b");

    @RestController
    static class Probe {
        @GetMapping("/t/clients/{id}")
        String primitive(@PathVariable("id") @IdOf(PublicIdKind.CLIENT) long id) {
            return "id=" + id;
        }

        @GetMapping("/t/staff/{staffId}")
        String boxed(@PathVariable("staffId") @IdOf(PublicIdKind.STAFF) Long staffId) {
            return "id=" + staffId;
        }

        @GetMapping("/t/q")
        String query(@org.springframework.web.bind.annotation.RequestParam(name = "staffId", required = false)
                @IdOf(PublicIdKind.STAFF) Long staffId) {
            return "id=" + staffId;
        }

        @GetMapping("/t/svc/{serviceId}")
        String asInt(@PathVariable("serviceId") @IdOf(PublicIdKind.SERVICE) int serviceId) {
            return "id=" + serviceId;
        }

        @GetMapping("/t/plain/{id}")
        String plain(@PathVariable("id") long id) {
            return "id=" + id;
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        PublicIds ids = mock(PublicIds.class);
        when(ids.find(any(), any())).thenReturn(Optional.empty());
        when(ids.find(eq(PublicIdKind.CLIENT), eq(CLIENT_UUID))).thenReturn(Optional.of(17L));
        when(ids.find(eq(PublicIdKind.SERVICE), eq(CLIENT_UUID))).thenReturn(Optional.of(23L));
        var adapterFirst = IdOfArgumentResolver.Registration.idOfArgumentResolverFirst(ids);
        mvc = MockMvcBuilders.standaloneSetup(new Probe())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
        // standalone setup has no context: put the resolver first on its adapter by hand
        org.springframework.web.servlet.DispatcherServlet ds = mvc.getDispatcherServlet();
        ds.getWebApplicationContext().getBeansOfType(
                org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter.class)
                .values().forEach(a -> adapterFirst.postProcessAfterInitialization(a, "adapter"));
    }

    @Test
    @DisplayName("numbers still bind as before; a public UUID binds as the internal id")
    void bothForms() throws Exception {
        mvc.perform(get("/t/clients/17")).andExpect(content().string("id=17"));
        mvc.perform(get("/t/clients/" + CLIENT_UUID)).andExpect(status().isOk()).andExpect(content().string("id=17"));
        mvc.perform(get("/t/clients/" + CLIENT_UUID.toString().toUpperCase())).andExpect(content().string("id=17"));
        mvc.perform(get("/t/staff/9")).andExpect(content().string("id=9"));
        mvc.perform(get("/t/svc/23")).andExpect(content().string("id=23"));
        mvc.perform(get("/t/svc/" + CLIENT_UUID)).andExpect(status().isOk()).andExpect(content().string("id=23"));
        mvc.perform(get("/t/q").param("staffId", "9")).andExpect(content().string("id=9"));
        mvc.perform(get("/t/q")).andExpect(content().string("id=null"));
        mvc.perform(get("/t/q").param("staffId", "0x9")).andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("UUID of the wrong kind or unknown → 404; garbage and 0x/+ forms → 400")
    void rejects() throws Exception {
        mvc.perform(get("/t/staff/" + CLIENT_UUID)).andExpect(status().isNotFound());
        mvc.perform(get("/t/clients/" + UUID.randomUUID())).andExpect(status().isNotFound());
        for (String bad : new String[] {"abc", "0x11", "+17", "1-2-3-4-5", "17abc"}) {
            mvc.perform(get("/t/clients/" + bad)).andExpect(status().isBadRequest());
        }
    }

    @Test
    @DisplayName("parameters without @IdOf are untouched")
    void plainUntouched() throws Exception {
        mvc.perform(get("/t/plain/5")).andExpect(content().string("id=5"));
        mvc.perform(get("/t/plain/" + CLIENT_UUID)).andExpect(status().isBadRequest());
    }
}
