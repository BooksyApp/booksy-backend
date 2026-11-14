package com.booksy.business.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.business.dto.PublicStudioDetailDto;
import com.booksy.business.dto.PublicStudioDto;
import com.booksy.business.service.PublicStudioService;

/**
 * Public studio discovery for the customer app. #72: all SQL / assembly lives in
 * {@link PublicStudioService}; this is only the HTTP mapping.
 */
@RestController
@RequestMapping("/api/public/studios")
public class PublicStudioController {

    private final PublicStudioService studios;

    public PublicStudioController(PublicStudioService studios) {
        this.studios = studios;
    }

    @GetMapping
    public List<PublicStudioDto> listStudios(
            @RequestParam(required = false, defaultValue = "") String query,
            @RequestParam(required = false) Double minLat,
            @RequestParam(required = false) Double maxLat,
            @RequestParam(required = false) Double minLng,
            @RequestParam(required = false) Double maxLng,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false, defaultValue = "false") boolean openNow,
            @RequestParam(required = false) String q) {
        return studios.listStudios(query, minLat, maxLat, minLng, maxLng, limit, openNow, q);
    }

    @GetMapping("/{studioId}")
    public PublicStudioDetailDto getStudio(@PathVariable long studioId) {
        return studios.findStudio(studioId).orElseThrow(StudioNotFoundException::new);
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    private static class StudioNotFoundException extends RuntimeException {}
}
