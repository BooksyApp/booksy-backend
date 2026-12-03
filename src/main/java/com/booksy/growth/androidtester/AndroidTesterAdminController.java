package com.booksy.growth.androidtester;

import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Android tester requests for the back office (FULL admins only, see AdminAccess). */
@RestController
@RequestMapping("/api/admin/android-testers")
@PreAuthorize("hasRole('ADMIN')")
public class AndroidTesterAdminController {

    private final AndroidTesterService service;

    public AndroidTesterAdminController(AndroidTesterService service) {
        this.service = service;
    }

    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String status,
            @RequestParam(required = false) String app) {
        return service.list(status, app);
    }

    @PostMapping("/{id}/added")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void added(@PathVariable long id) {
        service.markAdded(id);
    }

    @PostMapping("/{id}/resend")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resend(@PathVariable long id) {
        service.resend(id);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        service.delete(id);
    }
}
