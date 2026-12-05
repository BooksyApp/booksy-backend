package com.booksy.platform.ops;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ControlPulseLogicTest {

    @Test
    void mailIsOkUnlessMoreThanHalfFailed() {
        assertTrue(ControlPulseService.mailOk(0, 0));
        assertTrue(ControlPulseService.mailOk(20, 10));
        assertFalse(ControlPulseService.mailOk(20, 11));
        assertTrue(ControlPulseService.mailOk(20, 0));
    }
}
