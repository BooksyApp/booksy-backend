package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.growth.dto.BuyPackageRequest;
import com.booksy.growth.dto.ServicePackageRequest;
import com.booksy.growth.service.PackageService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * #301: prepaid session packages.
 *
 *   POST /api/packages/business/{bid}          define a package (owner)
 *   GET  /api/packages/business/{bid}          list a business's packages
 *   POST /api/packages/business/{bid}/buy      a client buys one {clientId, packageId}
 *   GET  /api/packages/client/{clientId}       a client's packages + remaining sessions
 */
@RestController
@RequestMapping("/api/packages")
public class PackageController {

    private final PackageService packages;

    public PackageController(PackageService packages) {
        this.packages = packages;
    }

    @GrowthIdsOut.Out(PublicIdKind.SERVICE_PACKAGE)
    @PostMapping("/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@PathVariable long businessId, @Valid @RequestBody ServicePackageRequest body) {
        return packages.createPackage(businessId, body);
    }

    @GrowthIdsOut.Out(PublicIdKind.SERVICE_PACKAGE)
    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> list(@PathVariable long businessId) {
        return packages.listPackages(businessId);
    }

    /** Retire or restore a package (body {"active": false}); sessions already sold stay usable. */
    @PostMapping("/business/{businessId}/{id}/active")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setActive(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.SERVICE_PACKAGE) long id,
                          @RequestBody Map<String, Object> body) {
        packages.setActive(businessId, id, !Boolean.FALSE.equals(body.get("active")));
    }

    @GrowthIdsOut.Out(PublicIdKind.CLIENT_PACKAGE)
    @PostMapping("/business/{businessId}/buy")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> buy(@PathVariable long businessId, @Valid @RequestBody BuyPackageRequest body) {
        return packages.buy(businessId, body.clientId(), body.packageId());
    }

    @GrowthIdsOut.Out(PublicIdKind.CLIENT_PACKAGE)
    @GetMapping("/client/{clientId}")
    public List<Map<String, Object>> forClient(@PathVariable @IdOf(PublicIdKind.CLIENT) long clientId) {
        return packages.listForClient(clientId);
    }
}
