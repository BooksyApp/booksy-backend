package com.booksy.catalog.service;

import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.dto.ResourceTypeDto;
import com.booksy.catalog.dto.ResourceTypeRequest;
import com.booksy.catalog.model.ResourceType;
import com.booksy.catalog.repository.ResourceTypeRepository;

/** #282: minimal CRUD for a business's shared physical resource pools (rooms,
 * equipment) — a service can then optionally require one at booking time. */
@Service
@RequiredArgsConstructor
public class ResourceTypeService {

    private final ResourceTypeRepository repository;

    public List<ResourceTypeDto> listForBusiness(Long businessId) {
        return repository.findByBusinessIdAndIsActiveTrue(businessId).stream().map(this::toDto).toList();
    }

    @Transactional
    public ResourceTypeDto create(Long businessId, ResourceTypeRequest req) {
        ResourceType entity = ResourceType.builder()
                .businessId(businessId)
                .name(req.name())
                .quantity(req.quantity() != null ? req.quantity() : 1)
                .isActive(true)
                .build();
        return toDto(repository.save(entity));
    }

    @Transactional
    public void deactivate(Long businessId, Long id) {
        ResourceType entity = repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Resource type not found: " + id));
        if (!entity.getBusinessId().equals(businessId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Not your resource type");
        }
        entity.setIsActive(false);
        repository.save(entity);
    }

    private ResourceTypeDto toDto(ResourceType r) {
        return new ResourceTypeDto(r.getId(), r.getBusinessId(), r.getName(), r.getQuantity(), r.getIsActive());
    }
}
