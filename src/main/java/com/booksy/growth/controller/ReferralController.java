package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Stub endpoints for the referral program feature.
 *  Frontend ReferralProgramPage calls these; until the referral module is fully
 *  implemented this controller returns 404/empty responses so the UI degrades
 *  gracefully (shows "Coming Soon") instead of crashing with 404s in the console.
 */
@RestController
@RequestMapping("/api/referrals")
public class ReferralController {

    @GetMapping("/codes/business/{businessId}")
    public List<Map<String, Object>> getCodesByBusiness(@PathVariable long businessId) {
        return List.of();
    }

    @GetMapping("/codes/{code}")
    public Map<String, Object> getCodeByCode(@PathVariable String code) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral code not found");
    }

    @PostMapping("/codes")
    public Map<String, Object> createCode(@RequestBody Map<String, Object> body) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral codes not implemented");
    }

    @GetMapping("/analytics/business/{businessId}")
    public Map<String, Object> getAnalytics(@PathVariable long businessId) {
        return Map.of(
                "totalReferralCodes", 0,
                "activeReferralCodes", 0,
                "totalUsages", 0,
                "successfulUsages", 0,
                "totalRewardsGiven", 0.0,
                "totalRewardsEarned", 0.0,
                "totalPointsGiven", 0,
                "totalPointsEarned", 0,
                "totalReferredClients", 0,
                "totalReferredBusinesses", 0
        );
    }

    @GetMapping("/usages/business/{businessId}")
    public List<Map<String, Object>> getUsages(@PathVariable long businessId) {
        return List.of();
    }

    @PostMapping("/use")
    public Map<String, Object> useCode(@RequestBody Map<String, Object> body) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral usage not implemented");
    }

    @PutMapping("/usages/{usageId}/process")
    public Map<String, Object> processReward(@PathVariable long usageId) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral reward processing not implemented");
    }

    @GetMapping("/codes/owner/{ownerId}")
    public Map<String, Object> getCodeByOwner(@PathVariable long ownerId) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral code not found");
    }

    @GetMapping("/codes/business/{businessId}/universal")
    public Map<String, Object> getUniversalCode(@PathVariable long businessId) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Universal referral code not found");
    }

    @DeleteMapping("/codes/{id}")
    public void deleteCode(@PathVariable long id) {
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Referral code deletion not implemented");
    }
}
