package com.booksy.growth.funnel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class UaFamilyTest {

    @Test
    void iphoneSafari() {
        var p = UaFamily.parse("Mozilla/5.0 (iPhone; CPU iPhone OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1");
        assertEquals("iOS", p.os());
        assertEquals("Safari", p.browser());
        assertEquals("mobile", p.deviceType());
    }

    @Test
    void windowsChromeAndEdge() {
        var c = UaFamily.parse("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36");
        assertEquals("Windows", c.os());
        assertEquals("Chrome", c.browser());
        assertEquals("desktop", c.deviceType());
        assertEquals("Edge", UaFamily.parse("Mozilla/5.0 (Windows NT 10.0) Chrome/126.0 Safari/537.36 Edg/126.0").browser());
    }

    @Test
    void androidTabletAndBlank() {
        assertEquals("tablet", UaFamily.parse("Mozilla/5.0 (Linux; Android 13; SM-X700) Chrome/126.0 Safari/537.36").deviceType());
        assertNull(UaFamily.parse(" ").os());
        assertNull(UaFamily.parse(null).browser());
    }
}
