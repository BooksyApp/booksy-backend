package com.booksy.catalog.controller;

import java.util.List;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.catalog.dto.ResourceTypeDto;
import com.booksy.catalog.dto.ResourceTypeRequest;
import com.booksy.catalog.service.ResourceTypeService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/** #282: business-scoped CRUD for shared physical resource pools (rooms, equipment). */
@RestController
@RequiredArgsConstructor
@IdsOut(PublicIdKind.RESOURCE_TYPE)
public class ResourceTypeController {

    private final ResourceTypeService resourceTypeService;

    @GetMapping("/api/resource-types/business/{businessId}")
    public List<ResourceTypeDto> list(@PathVariable Long businessId) {
        return resourceTypeService.listForBusiness(businessId);
    }

    @PostMapping("/api/resource-types/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public ResourceTypeDto create(@PathVariable Long businessId, @Valid @RequestBody ResourceTypeRequest request) {
        return resourceTypeService.create(businessId, request);
    }

    @DeleteMapping("/api/resource-types/business/{businessId}/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deactivate(@PathVariable Long businessId, @PathVariable @IdOf(PublicIdKind.RESOURCE_TYPE) Long id) {
        resourceTypeService.deactivate(businessId, id);
    }
}
