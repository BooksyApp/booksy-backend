package com.booksy.growth.lead;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.booksy.platform.web.GlobalExceptionHandler;

class PublicSalonInterestControllerTest {

    SalonLeadService service = mock(SalonLeadService.class);
    MockMvc mvc = MockMvcBuilders.standaloneSetup(new PublicSalonInterestController(service))
            .setControllerAdvice(new GlobalExceptionHandler()).build();

    static final String OK = "{\"salonName\":\"Salon X\",\"contactName\":\"Aysel\",\"phone\":\"050 123 45 67\","
            + "\"email\":\"a@b.az\",\"address\":\"Nizami 12\",\"preferredTime\":\"ANY\",\"website\":\"\",\"locale\":\"az\"}";

    @Test
    void validRequestIs202Received() throws Exception {
        mvc.perform(post("/api/public/salon-interest").contentType(MediaType.APPLICATION_JSON).content(OK))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("RECEIVED"));
        verify(service).submit(any(), anyString(), anyString());
    }

    @Test
    void invalidEmailIs400WithFieldMessage() throws Exception {
        mvc.perform(post("/api/public/salon-interest").contentType(MediaType.APPLICATION_JSON)
                        .content(OK.replace("a@b.az", "not-an-email")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("email:")));
    }

    @Test
    void missingRequiredFieldsAre400() throws Exception {
        mvc.perform(post("/api/public/salon-interest").contentType(MediaType.APPLICATION_JSON).content("{\"salonName\":\"x\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void badPreferredTimeIs400() throws Exception {
        mvc.perform(post("/api/public/salon-interest").contentType(MediaType.APPLICATION_JSON)
                        .content(OK.replace("ANY", "NOON")))
                .andExpect(status().isBadRequest());
    }
}
