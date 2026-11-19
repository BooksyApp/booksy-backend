package com.booksy.booking.controller;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.service.AnalyticsDashboardService;
import com.booksy.booking.service.AnalyticsService;
import com.booksy.booking.service.OwnerBranchReportService;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Analytics endpoints derived from the appointments table.
 *
 * Routes:  /api/analytics/business/{id}/**
 * All endpoints support optional ?startDate=YYYY-MM-DD&endDate=YYYY-MM-DD.
 * Defaults: last 30 days if not supplied.
 *
 * #72: all SQL and assembly now live in {@link AnalyticsService}; this class only
 * binds request params.
 */
@com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.BUSINESS, keys = {@com.booksy.platform.ids.api.IdsOut.Key(name = "mostPopularServiceId", kind = com.booksy.platform.ids.api.PublicIdKind.SERVICE), @com.booksy.platform.ids.api.IdsOut.Key(name = "highestRevenueServiceId", kind = com.booksy.platform.ids.api.PublicIdKind.SERVICE)}) // aggregates
@RestController
@RequestMapping("/api/analytics")
public class AnalyticsController {

    private final AnalyticsService analytics;
    private final OwnerBranchReportService branchReport;
    private final AnalyticsDashboardService dashboard;

    public AnalyticsController(AnalyticsService analytics, OwnerBranchReportService branchReport,
            AnalyticsDashboardService dashboard) {
        this.analytics = analytics;
        this.branchReport = branchReport;
        this.dashboard = dashboard;
    }

    /**
     * HUB-V3: the Reports dashboard — KPIs for the period and the one before it, revenue
     * trend, channels, team occupancy, busiest hours and monthly cohorts, in one call.
     */
    @GetMapping("/business/{businessId}/dashboard")
    public Map<String, Object> getDashboard(
            @PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "UTC") String timezone) {
        return dashboard.getDashboard(businessId, startDate, endDate, timezone);
    }

    /**
     * FG-W5-09: the owner's salons side by side. Owner-only (TeamPermissions); the salons are
     * those of the verified X-User-Id, so anyone else gets an empty list.
     */
    @GetMapping("/owner/branch-comparison")
    @IdsOut(PublicIdKind.BUSINESS)
    public List<Map<String, Object>> getBranchComparison(
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "UTC") String timezone) {
        if (userId == null || !userId.matches("\\d+")) return List.of();
        return branchReport.compare(Long.parseLong(userId), startDate, endDate, timezone);
    }

    @GetMapping("/business/{businessId}/overview")
    public Map<String, Object> getOverview(
            @PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "UTC") String timezone) {
        return analytics.getOverview(businessId, startDate, endDate, timezone);
    }

    /** What empty chairs cost, and what the cancellation policy recorded for them. */
    @GetMapping("/business/{businessId}/no-shows")
    public Map<String, Object> getNoShowImpact(
            @PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "UTC") String timezone) {
        return analytics.getNoShowImpact(businessId, startDate, endDate, timezone);
    }

    /** What the salon's offers cost it, and what they brought in. */
    @GetMapping("/business/{businessId}/discounts")
    public Map<String, Object> getDiscountImpact(
            @PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "UTC") String timezone) {
        return analytics.getDiscountImpact(businessId, startDate, endDate, timezone);
    }

    @GetMapping("/business/{businessId}/revenue")
    public Map<String, Object> getRevenue(
            @PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "UTC") String timezone) {
        return analytics.getRevenue(businessId, startDate, endDate, timezone);
    }

    @GetMapping("/business/{businessId}/bookings")
    public Map<String, Object> getBookings(
            @PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "UTC") String timezone) {
        return analytics.getBookings(businessId, startDate, endDate, timezone);
    }

    @GetMapping("/business/{businessId}/clients")
    public Map<String, Object> getClients(
            @PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "UTC") String timezone) {
        return analytics.getClients(businessId, startDate, endDate, timezone);
    }

    /** R02: the clients booqi brought (marketplace) apart from the salon's own (its link, its QR code). */
    @GetMapping("/business/{businessId}/client-sources")
    public Map<String, Object> getClientSources(@PathVariable int businessId) {
        return analytics.getClientSources(businessId);
    }

    @GetMapping("/business/{businessId}/services")
    public Map<String, Object> getServices(
            @PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "UTC") String timezone) {
        return analytics.getServices(businessId, startDate, endDate, timezone);
    }

    // ── lightweight / stub tabs ────────────────────────────────────────────

    @GetMapping("/business/{businessId}/performance")
    public Map<String, Object> getPerformance(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getPerformance(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/cancellations")
    public Map<String, Object> getCancellations(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getCancellations(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/peak-hours")
    public Map<String, Object> getPeakHours(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getPeakHours(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/customer-retention")
    public Map<String, Object> getCustomerRetention(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getCustomerRetention(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/profitability")
    public Map<String, Object> getProfitability(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getProfitability(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/payment-methods")
    public Map<String, Object> getPaymentMethods(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getPaymentMethods(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/seasonal")
    public Map<String, Object> getSeasonal(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getSeasonal(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/service-duration")
    public Map<String, Object> getServiceDuration(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getServiceDuration(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/wait-times")
    public Map<String, Object> getWaitTimes(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getWaitTimes(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/booking-lead-time")
    public Map<String, Object> getBookingLeadTime(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getBookingLeadTime(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/revenue-per-hour")
    public Map<String, Object> getRevenuePerHour(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getRevenuePerHour(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/customer-acquisition")
    public Map<String, Object> getCustomerAcquisition(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getCustomerAcquisition(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/service-bundles")
    public Map<String, Object> getServiceBundles(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getServiceBundles(businessId, startDate, endDate);
    }

    @GetMapping("/business/{businessId}/growth-forecast")
    public Map<String, Object> getGrowthForecast(@PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate) {
        return analytics.getGrowthForecast(businessId, startDate, endDate);
    }
}
