package com.booksy.platform.analytics.v2.b;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

class AnalyticsBVersionShareTest {

    @Test
    void versionsCompareNumerically() {
        assertTrue(AnalyticsBProductService.compareVersions("1.10.0", "1.9.9") > 0);
        assertTrue(AnalyticsBProductService.compareVersions("0.7.25", "0.7.3") > 0);
        assertEquals(0, AnalyticsBProductService.compareVersions("2.0", "2.0.0"));
    }

    @SuppressWarnings("unchecked")
    @Test
    void outdatedShareIsDevicesNotOnTheNewestVersion() {
        Map<String, Long> v = new LinkedHashMap<>();
        v.put("0.7.9", 3L);
        v.put("0.7.25", 6L);
        v.put("0.7.1", 1L);
        List<Map<String, Object>> apps = AnalyticsBProductService.versionShares(Map.of("ios_business", v));
        Map<String, Object> app = apps.get(0);
        assertEquals("0.7.25", app.get("latest"));
        assertEquals(10L, app.get("devices"));
        Map<String, Object> rate = (Map<String, Object>) app.get("outdatedShare");
        assertEquals(40.0, rate.get("v"));
        assertEquals(4L, rate.get("num"));
        List<Map<String, Object>> versions = (List<Map<String, Object>>) app.get("versions");
        assertEquals("0.7.25", versions.get(0).get("version"));
        assertEquals(60.0, versions.get(0).get("share"));
    }
}
