package com.booksy.growth.funnel;

/**
 * SQL pieces shared by the customer funnel and the attribution report: the first-touch table of the
 * customer site's visitors (one row per anon_id) and the channel names. Channels are decided in one place
 * so a number in the funnel and a number in the attribution table can never disagree.
 */
final class AttributionSql {

    static final String CUSTOMER_APP = "web_customer";
    static final java.util.List<String> CHANNELS = java.util.List.of("instagram", "whatsapp", "qr", "google", "direct", "other");

    private AttributionSql() {}

    /** Channel of a first touch: instagram, whatsapp, qr, google, direct (nothing known) or other. */
    static String channel(String src, String medium, String linkCode) {
        String s = "LOWER(COALESCE(" + src + ", ''))";
        String m = "LOWER(COALESCE(" + medium + ", ''))";
        return "CASE WHEN " + s + " ~ '(^|[^a-z])qr([^a-z]|$)' OR " + m + " = 'qr' THEN 'qr'"
                + " WHEN " + s + " ~ 'insta|(^|[^a-z])ig([^a-z]|$)' THEN 'instagram'"
                + " WHEN " + s + " ~ 'whatsapp|(^|[^a-z])wa([^a-z]|$)' THEN 'whatsapp'"
                + " WHEN " + s + " ~ 'google|gmb' THEN 'google'"
                + " WHEN " + s + " = '' THEN (CASE WHEN " + linkCode + " IS NULL THEN 'direct' ELSE 'other' END)"
                + " ELSE 'other' END";
    }

    /**
     * {@code ft}: the first event of every customer-site visitor in the range, with its attribution (utm_source,
     * else the free {@code source} tag, else the short link's own utm). Two bind parameters: start, end.
     * {@code originSql} is the leading-" AND" tail from {@link FunnelDeviceService#originSql} on the alias e.
     */
    static String firstTouchCte(String originSql) {
        return firstTouchCte(originSql, "e.app = '" + CUSTOMER_APP + "'");
    }

    /** SQL predicate on alias e for {@code platform}: web | ios | android | all (null = all). Throws on anything else. */
    static String appCondition(String platform) {
        String p = platform == null || platform.isBlank() ? "all" : platform.trim().toLowerCase();
        return switch (p) {
            case "web" -> "e.app = 'web_customer'";
            case "ios" -> "e.app = 'ios_customer'";
            case "android" -> "e.app = 'android_customer'";
            case "all" -> "e.app IN " + FunnelSteps.CUSTOMER_APPS_SQL;
            default -> throw new IllegalArgumentException("unknown platform");
        };
    }

    static String firstTouchCte(String originSql, String appCond) {
        return "ft AS (SELECT DISTINCT ON (e.anon_id) e.anon_id, "
                + "COALESCE(e.utm_source, e.source, sl.utm_source) AS src, "
                + "COALESCE(e.utm_medium, sl.utm_medium) AS medium, "
                + "COALESCE(e.utm_campaign, sl.utm_campaign) AS campaign, e.link_code AS link_code "
                + "FROM funnel_events e LEFT JOIN short_links sl ON sl.code = e.link_code "
                + "WHERE " + appCond + " AND e.created_at >= ? AND e.created_at < ?" + originSql
                + " ORDER BY e.anon_id, e.created_at, e.id)";
    }

    /** The origin tail with the column qualified for alias e. */
    static String originTail(boolean includeTest) {
        return FunnelDeviceService.originSql(null, includeTest).replace("origin", "e.origin");
    }
}
