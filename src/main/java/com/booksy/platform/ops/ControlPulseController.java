package com.booksy.platform.ops;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Component pulse for the Nəzarət page (any admin level may read, see AdminAccess). */
@RestController
@RequestMapping("/api/admin/control")
@PreAuthorize("hasRole('ADMIN')")
public class ControlPulseController {

    private final ControlPulseService pulse;

    public ControlPulseController(ControlPulseService pulse) {
        this.pulse = pulse;
    }

    @GetMapping("/pulse")
    public Map<String, Object> pulse() {
        return pulse.pulse();
    }
}
