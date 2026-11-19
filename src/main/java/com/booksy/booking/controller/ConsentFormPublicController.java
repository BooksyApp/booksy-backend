package com.booksy.booking.controller;

import java.util.Map;

import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.ConsentFormService;

/**
 * FG-W4-02: the client's side, without a login. The token in the link is the only credential; it
 * expires at the end of the visit and works once.
 *
 * GET  /api/public/forms/{token}           the form, or that it is signed or expired
 * POST /api/public/forms/{token}/answers   sign: answers, typed full name and the consent tick
 */
@RestController
@RequestMapping("/api/public/forms")
public class ConsentFormPublicController {

    private final ConsentFormService forms;

    public ConsentFormPublicController(ConsentFormService forms) {
        this.forms = forms;
    }

    @GetMapping("/{token}")
    public Map<String, Object> form(@PathVariable String token) {
        return forms.publicForm(token);
    }

    @PostMapping("/{token}/answers")
    public Map<String, Object> sign(@PathVariable String token, @RequestBody ConsentFormService.SignRequest body) {
        return forms.sign(token, body);
    }
}
