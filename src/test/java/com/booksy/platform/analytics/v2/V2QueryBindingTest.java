package com.booksy.platform.analytics.v2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;

import org.junit.jupiter.api.Test;
import org.springframework.format.support.DefaultFormattingConversionService;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.bind.ServletRequestDataBinder;

class V2QueryBindingTest {

    @Test
    void queryStringBindsToWindow() {
        MockHttpServletRequest req = new MockHttpServletRequest();
        req.setParameter("from", "2026-12-01");
        req.setParameter("to", "2026-12-06");
        req.setParameter("includeTest", "true");
        req.setParameter("compare", "true");
        req.setParameter("grain", "week");
        req.setParameter("scope", "all");
        V2Query q = new V2Query();
        ServletRequestDataBinder binder = new ServletRequestDataBinder(q);
        binder.setConversionService(new DefaultFormattingConversionService());
        binder.bind(req);
        V2Window w = q.window();
        assertEquals(LocalDate.of(2026, 12, 1), w.from());
        assertEquals(6, w.days());
        assertTrue(w.includeTest() && w.compare() && w.week());
    }
}
