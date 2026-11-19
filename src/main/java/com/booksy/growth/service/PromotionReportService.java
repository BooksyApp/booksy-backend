package com.booksy.growth.service;

import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The numbers an advertiser is shown (ADS-01), from one query so the salon panel and the back office
 * can never disagree: viewable impressions, unique viewers, clicks, CTR, attributed bookings, cost per
 * click / booking, what was filtered as invalid, and the money (paid, spent, remaining, days left).
 */
@Service
@RequiredArgsConstructor
public class PromotionReportService {

    private final JdbcTemplate jdbc;

    private static final String SUMMARY_SQL =
            "SELECT p.id, p.business_id AS \"businessId\", b.name AS \"businessName\", p.country_code AS \"countryCode\", "
            + "p.starts_at AS \"startsAt\", p.ends_at AS \"endsAt\", p.paused_at AS \"pausedAt\", p.amount, "
            + "p.daily_budget AS \"dailyBudget\", p.days, p.currency, p.status, p.source, "
            + "CASE p.status "
            + "  WHEN 'ACTIVE' THEN GREATEST(0, EXTRACT(EPOCH FROM (p.ends_at - now()))) "
            + "  WHEN 'PAUSED' THEN GREATEST(0, EXTRACT(EPOCH FROM (p.ends_at - COALESCE(p.paused_at, now())))) "
            + "  WHEN 'ENDED' THEN 0 END AS \"remainingSeconds\", "
            + "COALESCE(SUM(s.impressions), 0) AS impressions, COALESCE(SUM(s.clicks), 0) AS clicks, "
            + "COALESCE(SUM(s.flagged_clicks), 0) AS \"flaggedClicks\", "
            + "COALESCE(SUM(s.filtered_impressions), 0) AS \"filteredImpressions\", "
            + "COALESCE(SUM(s.filtered_clicks), 0) AS \"filteredClicks\", "
            + "COALESCE(SUM(s.duplicate_impressions + s.duplicate_clicks), 0) AS duplicates, "
            + "(SELECT COUNT(DISTINCT e.viewer_key) FROM promotion_events e "
            + "  WHERE e.promotion_id = p.id AND e.kind = 'IMPRESSION' AND e.valid) AS \"uniqueViewers\", "
            + "(SELECT COUNT(*) FROM promotion_attributions a JOIN appointments ap ON ap.id = a.booking_id "
            + "  WHERE a.promotion_id = p.id AND ap.status <> 'CANCELLED') AS bookings "
            + "FROM salon_promotions p JOIN businesses b ON b.id = p.business_id "
            + "LEFT JOIN promotion_stats s ON s.promotion_id = p.id "
            + "WHERE (?::bigint IS NULL OR p.business_id = ?) AND (?::bigint IS NULL OR p.id = ?) "
            + "AND (?::text IS NULL OR p.status = ?) "
            + "GROUP BY p.id, b.name ORDER BY p.created_at DESC LIMIT ?";

    /** Promotions with their measured results; any of the filters may be null. */
    public List<Map<String, Object>> list(Long businessId, Long promotionId, String status, int limit) {
        String st = status == null || status.isBlank() || "all".equalsIgnoreCase(status) ? null : status.trim().toUpperCase();
        List<Map<String, Object>> rows = jdbc.queryForList(SUMMARY_SQL,
                businessId, businessId, promotionId, promotionId, st, st, limit);
        rows.forEach(PromotionBudget::decorate);
        return rows;
    }

    /** One promotion's days, newest last, in Asia/Baku days (the bucket the events were written under). */
    public List<Map<String, Object>> daily(long businessId, long promotionId) {
        return jdbc.queryForList(
                "SELECT s.on_date AS \"onDate\", SUM(s.impressions) AS impressions, SUM(s.clicks) AS clicks, "
                + "SUM(s.unique_viewers) AS \"uniqueViewers\", SUM(s.flagged_clicks) AS \"flaggedClicks\", "
                + "SUM(s.filtered_impressions + s.filtered_clicks) AS \"filteredInvalid\", "
                + "SUM(s.duplicate_impressions + s.duplicate_clicks) AS duplicates, "
                + "(SELECT COUNT(*) FROM promotion_attributions a JOIN appointments ap ON ap.id = a.booking_id "
                + "  WHERE a.promotion_id = s.promotion_id AND a.day = s.on_date AND ap.status <> 'CANCELLED') AS bookings "
                + "FROM promotion_stats s JOIN salon_promotions p ON p.id = s.promotion_id "
                + "WHERE s.promotion_id = ? AND p.business_id = ? GROUP BY s.promotion_id, s.on_date ORDER BY s.on_date",
                promotionId, businessId);
    }
}
