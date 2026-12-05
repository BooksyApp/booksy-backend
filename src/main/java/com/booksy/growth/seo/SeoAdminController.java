package com.booksy.growth.seo;

import java.util.Map;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Findability of the public site for the back office (FULL admins only). */
@RestController
@RequestMapping("/api/admin/seo")
@PreAuthorize("hasRole('ADMIN')")
public class SeoAdminController {

    private final SeoSummaryService seo;

    public SeoAdminController(SeoSummaryService seo) {
        this.seo = seo;
    }

    @GetMapping("/summary")
    public Map<String, Object> summary() {
        return seo.summary();
    }
}
