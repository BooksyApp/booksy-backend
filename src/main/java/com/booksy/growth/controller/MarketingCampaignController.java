package com.booksy.growth.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.service.MarketingCampaignService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** salon-hub #46: real campaigns, replacing a page of hardcoded demo figures. */
@RestController
@RequestMapping("/api/marketing/campaigns")
public class MarketingCampaignController {

    private final MarketingCampaignService campaigns;

    public MarketingCampaignController(MarketingCampaignService campaigns) {
        this.campaigns = campaigns;
    }

    @GrowthIdsOut.Out(PublicIdKind.MARKETING_CAMPAIGN)
    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> list(@PathVariable long businessId) {
        return campaigns.list(businessId);
    }

    /** Audience size before committing — segment total and how many are actually reachable. */
    @GetMapping("/business/{businessId}/preview")
    public Map<String, Object> preview(@PathVariable long businessId,
            @RequestParam String segment, @RequestParam String channel) {
        return campaigns.preview(businessId, segment.toUpperCase(), channel.toUpperCase());
    }

    @GrowthIdsOut.Out(PublicIdKind.MARKETING_CAMPAIGN)
    @PostMapping("/business/{businessId}")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@PathVariable long businessId, @RequestBody Map<String, Object> body) {
        return campaigns.create(businessId, body);
    }

    /** Freeze the recipient list and hand off for delivery. */
    @GrowthIdsOut.Out(PublicIdKind.MARKETING_CAMPAIGN)
    @PostMapping("/business/{businessId}/{campaignId}/queue")
    public Map<String, Object> queue(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.MARKETING_CAMPAIGN) long campaignId) {
        return campaigns.queue(businessId, campaignId);
    }

    /** FG-W4-10: what a sent campaign brought back in the 14 days after each client's send. */
    @GetMapping("/business/{businessId}/{campaignId}/results")
    public Map<String, Object> results(@PathVariable long businessId,
            @PathVariable @IdOf(PublicIdKind.MARKETING_CAMPAIGN) long campaignId) {
        return campaigns.results(businessId, campaignId);
    }

    @GetMapping("/{campaignId}/recipients")
    public List<Map<String, Object>> recipients(@PathVariable @IdOf(PublicIdKind.MARKETING_CAMPAIGN) long campaignId) {
        return campaigns.recipients(campaignId);
    }
}
