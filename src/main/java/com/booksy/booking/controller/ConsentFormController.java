package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.ConsentFormService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W4-02: the salon's digital forms (builder). Writes need the settings permission (see
 * TeamPermissions); reads are open to the team.
 *
 * GET  /api/consent-forms/business/{businessId}   the salon's forms
 * POST /api/consent-forms/business/{businessId}   create a form
 * PUT  /api/consent-forms/{id}                    change a form, its fields and its services
 */
@RestController
@RequestMapping("/api/consent-forms")
public class ConsentFormController {

    private final ConsentFormService forms;

    public ConsentFormController(ConsentFormService forms) {
        this.forms = forms;
    }

    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> list(@PathVariable long businessId) {
        return forms.list(businessId);
    }

    @PostMapping("/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@PathVariable long businessId, @Valid @RequestBody ConsentFormService.FormRequest body) {
        return forms.create(businessId, body);
    }

    @PutMapping("/{id}")
    public Map<String, Object> update(@PathVariable @IdOf(PublicIdKind.CONSENT_FORM) long id,
                                      @RequestBody ConsentFormService.FormRequest body) {
        return forms.update(id, body);
    }
}
