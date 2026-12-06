package com.booksy.growth.pipeline;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class PipelineMessageTextTest {

    private static final String REGISTER = "https://business.getbooqi.tech/register";

    @Test
    void trimsAndKeepsRegistrationLinkUntouched() {
        String in = "Salam!\nQeydiyyat: " + REGISTER + " .";
        assertEquals(in, PipelineService.messageText(Map.of("firstMessage", "  " + in + "  "), "firstMessage"));
        assertEquals(REGISTER, PipelineFit.cleanAppStoreLinks(REGISTER));
    }

    @Test
    void blankBecomesNull() {
        assertNull(PipelineService.messageText(Map.of("followupMessage", "   "), "followupMessage"));
    }

    @Test
    void wrongStoreLinkIsRewritten() {
        String out = PipelineService.messageText(Map.of("firstMessage", "bax https://apps.apple.com/us/app/x/id1."), "firstMessage");
        assertEquals("bax " + PipelineFit.APP_STORE_LINK + ".", out);
    }

    @Test
    void overLengthRejected() {
        assertEquals("a".repeat(4000), PipelineService.messageText(Map.of("firstMessage", "a".repeat(4000)), "firstMessage"));
        assertThrows(ResponseStatusException.class,
                () -> PipelineService.messageText(Map.of("firstMessage", "a".repeat(4001)), "firstMessage"));
    }
}
