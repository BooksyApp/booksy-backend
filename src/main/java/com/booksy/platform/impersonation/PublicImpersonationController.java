package com.booksy.platform.impersonation;

import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A-01: the hub trades a one-time code for an owner session. Public; the code is the credential. */
@RestController
@RequestMapping("/api/public/impersonation")
@RequiredArgsConstructor
public class PublicImpersonationController {

    private final ImpersonationService impersonation;

    @PostMapping("/exchange")
    public Map<String, Object> exchange(@RequestBody(required = false) Map<String, String> body) {
        return impersonation.exchange(body == null ? null : body.get("code"));
    }
}
