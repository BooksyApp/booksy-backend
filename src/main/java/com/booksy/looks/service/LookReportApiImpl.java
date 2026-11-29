package com.booksy.looks.service;

import java.util.UUID;

import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.looks.api.LookReportApi;

@Component
public class LookReportApiImpl implements LookReportApi {

    private final LooksService looks;

    public LookReportApiImpl(LooksService looks) {
        this.looks = looks;
    }

    @Override
    public void report(long userId, UUID lookPublicId, String reason) {
        try {
            looks.report(userId, lookPublicId, reason);
        } catch (ResponseStatusException notPublic) {
            // The content report is already saved; a look that is no longer public needs nothing more.
        }
    }
}
