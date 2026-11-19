package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.ClientFieldService;
import com.booksy.booking.service.ClientTagService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * FG-W2-05 / FG-W2-06: the salon's client tags and client blocks.
 *   GET    /api/businesses/{businessId}/client-tags                 the salon's tags
 *   POST   /api/businesses/{businessId}/client-tags                 create {name, colour}
 *   DELETE /api/businesses/{businessId}/client-tags/{tagId}         delete a tag
 *   GET    /api/businesses/{businessId}/clients/{clientId}/crm      {tags, blocked, blockReason}
 *   PUT    /api/businesses/{businessId}/clients/{clientId}/tags     replace tags {tagIds}
 *   PUT    /api/businesses/{businessId}/clients/{clientId}/block    block {reason}
 *   DELETE /api/businesses/{businessId}/clients/{clientId}/block    unblock
 */
@RestController
@RequestMapping("/api/businesses/{businessId}")
public class ClientTagController {

    private final ClientTagService tags;
    private final ClientFieldService fields;

    public ClientTagController(ClientTagService tags, ClientFieldService fields) {
        this.tags = tags;
        this.fields = fields;
    }

    @GetMapping("/client-tags")
    public List<Map<String, Object>> tags(@PathVariable long businessId) {
        return tags.tags(businessId);
    }

    @PostMapping("/client-tags")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createTag(@PathVariable long businessId, @RequestBody TagRequest body) {
        return tags.createTag(businessId, body.name(), body.colour());
    }

    @PutMapping("/client-tags/{tagId}")
    public Map<String, Object> updateTag(@PathVariable long businessId,
            @PathVariable @IdOf(PublicIdKind.CLIENT_TAG) long tagId, @RequestBody TagRequest body) {
        return tags.updateTag(businessId, tagId, body.name(), body.colour());
    }

    @DeleteMapping("/client-tags/{tagId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTag(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT_TAG) long tagId) {
        tags.deleteTag(businessId, tagId);
    }

    @GetMapping("/clients/{clientId}/crm")
    public Map<String, Object> crm(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        return tags.crm(businessId, clientId);
    }

    @PutMapping("/clients/{clientId}/tags")
    public Map<String, Object> setTags(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
            @RequestBody TagsRequest body) {
        return tags.setTags(businessId, clientId, body.tagIds());
    }

    @PutMapping("/clients/{clientId}/block")
    public Map<String, Object> block(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId,
            @RequestBody BlockRequest body) {
        return tags.block(businessId, clientId, body.reason());
    }

    @DeleteMapping("/clients/{clientId}/block")
    public Map<String, Object> unblock(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        return tags.unblock(businessId, clientId);
    }

    // FG-W2-05 (rest): custom client fields.
    @GetMapping("/client-fields")
    public List<Map<String, Object>> fields(@PathVariable long businessId) {
        return fields.fields(businessId);
    }

    @PostMapping("/client-fields")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createField(@PathVariable long businessId, @RequestBody FieldRequest body) {
        return fields.createField(businessId, body.name(), body.type(), body.options());
    }

    @PutMapping("/client-fields/{fieldId}")
    public Map<String, Object> updateField(@PathVariable long businessId,
            @PathVariable @IdOf(PublicIdKind.CLIENT_FIELD) long fieldId, @RequestBody FieldRequest body) {
        return fields.updateField(businessId, fieldId, body.name(), body.options());
    }

    @DeleteMapping("/client-fields/{fieldId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteField(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CLIENT_FIELD) long fieldId) {
        fields.deleteField(businessId, fieldId);
    }

    @GetMapping("/clients/{clientId}/fields")
    public List<Map<String, Object>> clientFields(@PathVariable long businessId,
            @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        return fields.clientFields(businessId, clientId);
    }

    @PutMapping("/clients/{clientId}/fields")
    public List<Map<String, Object>> setClientFields(@PathVariable long businessId,
            @PathVariable @IdOf(PublicIdKind.CLIENT) long clientId, @RequestBody FieldValuesRequest body) {
        return fields.setClientFields(businessId, clientId, body.values());
    }

    /** Clients of the salon with this tag and/or matching this field value: their public ids. */
    @GetMapping("/clients/filter")
    public Map<String, Object> filter(@PathVariable long businessId, @RequestParam(required = false) String tagId,
            @RequestParam(required = false) String fieldId, @RequestParam(required = false) String value) {
        return Map.of("clientIds", fields.filterClients(businessId, tagId, fieldId, value));
    }

    public record FieldRequest(String name, String type, List<String> options) {}

    public record FieldValuesRequest(Map<String, String> values) {}

    public record TagRequest(String name, String colour) {}

    public record TagsRequest(List<String> tagIds) {}

    public record BlockRequest(String reason) {}
}
