package com.booksy.platform.admin;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdRefs;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/** Manage a salon (services, team, hours, gallery) and a customer account from the admin console. */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class AdminSalonManageController {

    private final AdminSalonManageService manage;
    private final PlatformSupportService support;
    private final PublicIds publicIds;

    // ----- services -----

    @IdsOut(PublicIdKind.SERVICE)
    @GetMapping("/businesses/{id}/services")
    public List<Map<String, Object>> services(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return manage.services(id);
    }

    @IdsOut(PublicIdKind.SERVICE)
    @PostMapping("/businesses/{id}/services")
    public Map<String, Object> createService(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                             @RequestBody Map<String, Object> body) {
        return manage.createService(actor(auth), id, body);
    }

    @IdsOut(PublicIdKind.SERVICE)
    @PutMapping("/businesses/{id}/services/{serviceId}")
    public Map<String, Object> updateService(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                             @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId,
                                             @RequestBody Map<String, Object> body) {
        return manage.updateService(actor(auth), id, serviceId, body);
    }

    @DeleteMapping("/businesses/{id}/services/{serviceId}")
    public Map<String, Object> deleteService(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                             @PathVariable @IdOf(PublicIdKind.SERVICE) long serviceId) {
        return manage.deleteService(actor(auth), id, serviceId);
    }

    // ----- staff -----

    @IdsOut(value = PublicIdKind.STAFF, keys = @IdsOut.Key(name = "serviceIds", kind = PublicIdKind.SERVICE))
    @GetMapping("/businesses/{id}/staff")
    public List<Map<String, Object>> staff(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return manage.staff(id);
    }

    @IdsOut(value = PublicIdKind.STAFF, keys = @IdsOut.Key(name = "serviceIds", kind = PublicIdKind.SERVICE))
    @PostMapping("/businesses/{id}/staff")
    public Map<String, Object> createStaff(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                           @RequestBody Map<String, Object> body) {
        return manage.createStaff(actor(auth), id, body);
    }

    @IdsOut(value = PublicIdKind.STAFF, keys = @IdsOut.Key(name = "serviceIds", kind = PublicIdKind.SERVICE))
    @PutMapping("/businesses/{id}/staff/{staffId}")
    public Map<String, Object> updateStaff(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                           @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
                                           @RequestBody Map<String, Object> body) {
        return manage.updateStaff(actor(auth), id, staffId, body);
    }

    /** Deactivates; the row stays for the bookings that point at it. */
    @IdsOut(value = PublicIdKind.STAFF, keys = @IdsOut.Key(name = "serviceIds", kind = PublicIdKind.SERVICE))
    @DeleteMapping("/businesses/{id}/staff/{staffId}")
    public Map<String, Object> deactivateStaff(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                               @PathVariable @IdOf(PublicIdKind.STAFF) long staffId) {
        return manage.deactivateStaff(actor(auth), id, staffId);
    }

    @IdsOut(value = PublicIdKind.STAFF, keys = @IdsOut.Key(name = "serviceIds", kind = PublicIdKind.SERVICE))
    @PutMapping("/businesses/{id}/staff/{staffId}/services")
    public Map<String, Object> setStaffServices(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                                @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
                                                @RequestBody Map<String, Object> body) {
        Set<Long> ids = new LinkedHashSet<>();
        if (body.get("serviceIds") instanceof List<?> list) {
            for (Object o : list) ids.add(IdRefs.toId(publicIds, PublicIdKind.SERVICE, o));
        }
        ids.remove(null);
        return manage.setStaffServices(actor(auth), id, staffId, ids);
    }

    // ----- hours -----

    @GetMapping("/businesses/{id}/hours")
    public List<Map<String, Object>> hours(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return manage.hours(id);
    }

    @PutMapping("/businesses/{id}/hours")
    public List<Map<String, Object>> setHours(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                              @RequestBody List<Map<String, Object>> body) {
        return manage.setHours(actor(auth), id, body);
    }

    // ----- photos (upload is the salon's own screen) -----

    @IdsOut(PublicIdKind.BUSINESS_PHOTO)
    @GetMapping("/businesses/{id}/photos")
    public List<Map<String, Object>> photos(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return manage.photos(id);
    }

    @DeleteMapping("/businesses/{id}/photos/{photoId}")
    public ResponseEntity<Void> deletePhoto(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                            @PathVariable @IdOf(PublicIdKind.BUSINESS_PHOTO) long photoId) {
        manage.deletePhoto(actor(auth), id, photoId);
        return ResponseEntity.noContent().build();
    }

    @IdsOut(PublicIdKind.BUSINESS_PHOTO)
    @PutMapping("/businesses/{id}/photos/{photoId}/cover")
    public List<Map<String, Object>> setCover(Authentication auth, @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                              @PathVariable @IdOf(PublicIdKind.BUSINESS_PHOTO) long photoId) {
        return manage.setCover(actor(auth), id, photoId);
    }

    // ----- customers -----

    @IdsOut(PublicIdKind.USER)
    @PutMapping("/customers/{id}")
    public Map<String, Object> updateCustomer(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id,
                                              @RequestBody Map<String, Object> body) {
        return manage.updateCustomer(actor(auth), id, body);
    }

    @IdsOut(PublicIdKind.USER)
    @PostMapping("/customers/{id}/password-reset")
    public Map<String, Object> resetCustomerPassword(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id) {
        return support.resetPassword(actor(auth), id);
    }

    @IdsOut(PublicIdKind.USER)
    @DeleteMapping("/customers/{id}")
    public ResponseEntity<Void> deleteCustomer(Authentication auth, @PathVariable @IdOf(PublicIdKind.USER) long id,
                                               @RequestBody Map<String, Object> body) {
        Object reason = body == null ? null : body.get("reason");
        support.deleteCustomer(actor(auth), id, reason == null ? null : String.valueOf(reason));
        return ResponseEntity.noContent().build();
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}
