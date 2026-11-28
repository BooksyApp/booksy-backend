package com.booksy.platform.security;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** m-19: the weekly-top route is public in the edge filter's list (SecurityConfig has /api/public/looks/*). */
class PublicLooksRoutesTest {
    @Test
    void weeklyTopIsAPublicGet() {
        assertTrue(PublicRoutes.isPublic("GET", "/api/public/looks/weekly-top"));
    }
}
