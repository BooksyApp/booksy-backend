package com.booksy.growth.controller;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.MarketingAutomationService;

/** FG-W2-08: the salon's automatic birthday / win-back messages. Under /api/businesses/{businessId} so the tenant filter checks ownership. */
@RestController
@RequiredArgsConstructor
public class MarketingAutomationController {

    private final MarketingAutomationService automation;

    @GetMapping("/api/businesses/{businessId}/marketing-automation")
    public Map<String, Object> get(@PathVariable long businessId) {
        return automation.get(businessId);
    }

    @PutMapping("/api/businesses/{businessId}/marketing-automation")
    public Map<String, Object> update(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        return automation.update(businessId, body);
    }
}
