package com.booksy.platform.web;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** #37/#41: one consistent, non-leaking error contract. */
class GlobalExceptionHandlerTest {

    @RestController
    static class BoomController {
        @GetMapping("/boom/runtime")
        String runtime() {
            throw new RuntimeException("connection refused: jdbc:postgresql://secret-host:5432 constraint uq_users_email");
        }

        @GetMapping("/boom/dataintegrity")
        String dataIntegrity() {
            throw new DataIntegrityViolationException("duplicate key value violates unique constraint \"uq_users_email\"");
        }

        @GetMapping("/boom/notfound")
        String notFound() {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Widget 7 not found");
        }

        @GetMapping("/boom/server-reason")
        String serverReason() {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "failed at SecretDao.line42");
        }

        @GetMapping("/boom/typed")
        String typed(@RequestParam int n) {
            return "ok " + n;
        }

        @GetMapping("/boom/rawparse")
        String rawParse(@RequestParam String v) {
            return "n=" + Integer.parseInt(v); // #43: hand-parsed Map value
        }

        @GetMapping("/boom/rawdate")
        String rawDate(@RequestParam String d) {
            return "d=" + java.time.LocalDate.parse(d); // #42: hand-parsed date
        }
    }

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new BoomController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("a generic 500 body carries no exception text")
    void genericFiveHundredIsOpaque() throws Exception {
        mvc.perform(get("/boom/runtime"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("An unexpected error occurred"))
                .andExpect(jsonPath("$.status").value(500));
    }

    @Test
    @DisplayName("a DataIntegrityViolation maps to an opaque 409")
    void dataIntegrityIsOpaqueConflict() throws Exception {
        mvc.perform(get("/boom/dataintegrity"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("The request conflicts with the current state of the resource"));
    }

    @Test
    @DisplayName("a 4xx ResponseStatusException keeps its developer-authored reason")
    void clientErrorKeepsReason() throws Exception {
        mvc.perform(get("/boom/notfound"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Widget 7 not found"));
    }

    @Test
    @DisplayName("a 5xx ResponseStatusException drops its reason string")
    void serverErrorDropsReason() throws Exception {
        mvc.perform(get("/boom/server-reason"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("Internal Server Error"));
    }

    @Test
    @DisplayName("a wrong-typed query param is a generic 400, not a 500")
    void typeMismatchIsBadRequest() throws Exception {
        mvc.perform(get("/boom/typed").param("n", "not-a-number"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Malformed or invalid request"));
    }

    @Test
    @DisplayName("#43: NumberFormatException from hand-parsed input is 400, not 500")
    void rawNumberParseIsBadRequest() throws Exception {
        mvc.perform(get("/boom/rawparse").param("v", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Malformed or invalid request"));
    }

    @Test
    @DisplayName("#42: DateTimeParseException from hand-parsed input is 400, not 500")
    void rawDateParseIsBadRequest() throws Exception {
        mvc.perform(get("/boom/rawdate").param("d", "not-a-date"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Malformed or invalid request"));
    }
}
