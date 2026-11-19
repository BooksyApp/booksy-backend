package com.booksy.messaging.controller;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.messaging.dto.MessagingDto.AdminReportView;
import com.booksy.messaging.service.MessagingService;

/** Back office, read-only: the reports people filed about conversations. ADMIN only (/api/admin/**). */
@RestController
@RequestMapping("/api/admin/messaging")
@RequiredArgsConstructor
public class MessagingAdminController {

    private final MessagingService service;

    @GetMapping("/reports")
    public List<AdminReportView> reports(@RequestParam(defaultValue = "100") int limit) {
        return service.adminReports(limit);
    }
}
