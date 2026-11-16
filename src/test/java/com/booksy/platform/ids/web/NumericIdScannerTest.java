package com.booksy.platform.ids.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class NumericIdScannerTest {

    private final ObjectMapper om = new ObjectMapper();

    private java.util.List<String> scan(String json) throws Exception {
        return NumericIdScanner.leaks(om.readTree(json), Set.of());
    }

    @Test
    void numericIdsAnywhereAreLeaks() throws Exception {
        assertThat(scan("{\"id\":5}")).containsExactly("$.id");
        assertThat(scan("{\"items\":[{\"id\":\"3f2b1c4d-0000-4a5b-8c9d-0123456789ab\",\"staffId\":7}]}"))
                .containsExactly("$.items[0].staffId");
        assertThat(scan("{\"business_id\":1,\"serviceIds\":[1,2]}")).containsExactly("$.business_id", "$.serviceIds[0]");
        assertThat(scan("[{\"clientId\":9}]")).containsExactly("$[0].clientId");
    }

    @Test
    void uuidsRefsAndNonIdNumbersAreClean() throws Exception {
        assertThat(scan("{\"id\":\"3f2b1c4d-0000-4a5b-8c9d-0123456789ab\",\"staffId\":null,\"price\":25,"
                + "\"durationMinutes\":60,\"ref\":\"T-1234\",\"serviceIds\":[\"a\"]}")).isEmpty();
    }

    @Test
    void allowListIsHonoured() throws Exception {
        assertThat(NumericIdScanner.leaks(om.readTree("{\"stripeId\":5}"), Set.of("stripeId"))).isEmpty();
    }
}
