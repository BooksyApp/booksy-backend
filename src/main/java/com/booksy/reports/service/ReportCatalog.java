package com.booksy.reports.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * FG-W5-07: everything the report builder may put in SQL. A request names datasets, columns,
 * groupings and filter values by KEY; the SQL text below is the only SQL that ever runs, and a key
 * that is not in a dataset is refused. Nothing the caller sends is concatenated into a statement.
 */
public final class ReportCatalog {

    private ReportCatalog() {}

    /** A selectable column. {@code rowExpr} null = only meaningful grouped; {@code aggExpr} null = cannot be summed. */
    public record Column(String key, String label, String type, String rowExpr, String aggExpr) {}

    /** A grouping: the SQL expression that is both the group key and the first output column. */
    public record Dim(String key, String label, String type, String expr) {}

    public enum FilterKind { STAFF, SERVICE, STATUS, SOURCE }

    public record Dataset(String key, String label, String from, String scope, String dateExpr,
                          Map<String, Column> columns, Map<String, Dim> groupBys, String defaultGroupBy,
                          Map<FilterKind, String> filterExprs, Set<String> statuses, Set<String> sources) {}

    private static Map<String, Column> cols(Column... cs) {
        Map<String, Column> m = new LinkedHashMap<>();
        for (Column c : cs) m.put(c.key(), c);
        return m;
    }

    private static Map<String, Dim> dims(Dim... ds) {
        Map<String, Dim> m = new LinkedHashMap<>();
        for (Dim d : ds) m.put(d.key(), d);
        return m;
    }

    private static Dim day(String col) {
        return new Dim("day", "Day", "date", col);
    }

    private static Dim week(String col) {
        return new Dim("week", "Week", "date", "date_trunc('week', " + col + ")::date");
    }

    private static Dim month(String col) {
        return new Dim("month", "Month", "date", "date_trunc('month', " + col + ")::date");
    }

    static final Set<String> BOOKING_STATUSES = Set.of("PENDING", "CONFIRMED", "COMPLETED", "CANCELLED", "NO_SHOW");
    static final Set<String> BOOKING_SOURCES = Set.of(
            "web", "web_marketplace", "web_link", "qr", "hub", "admin", "api", "import", "widget", "app_ios", "app_android", "unknown");
    static final Set<String> SALE_STATUSES = Set.of("COMPLETED", "REFUNDED", "PARTIALLY_REFUNDED", "CANCELLED", "PENDING");
    static final Set<String> CLIENT_STATUSES = Set.of("ACTIVE", "INACTIVE", "BLOCKED");

    private static final String APPT_FROM = "appointments a "
            + "LEFT JOIN staff st ON st.id = a.staff_id AND st.business_id = a.business_id "
            + "LEFT JOIN services sv ON sv.id = a.service_id AND sv.business_id = a.business_id";
    private static final String STAFF_EXPR = "COALESCE(st.name, '-')";
    private static final String SERVICE_EXPR = "COALESCE(sv.name, a.service_name, '-')";

    private static final Map<FilterKind, String> APPT_FILTERS = Map.of(
            FilterKind.STAFF, "a.staff_id = ?",
            FilterKind.SERVICE, "a.service_id = ?",
            FilterKind.STATUS, "a.status",
            FilterKind.SOURCE, "COALESCE(a.booking_source, 'unknown')");

    public static final Map<String, Dataset> DATASETS;

    static {
        Map<String, Dataset> m = new LinkedHashMap<>();

        m.put("bookings", new Dataset("bookings", "Bookings", APPT_FROM,
                "a.business_id = ?", "a.appointment_date",
                cols(
                        new Column("date", "Date", "date", "a.appointment_date", null),
                        new Column("time", "Start", "text", "to_char(a.start_time, 'HH24:MI')", null),
                        new Column("status", "Status", "text", "a.status", null),
                        new Column("service", "Service", "text", SERVICE_EXPR, null),
                        new Column("staff", "Staff", "text", STAFF_EXPR, null),
                        new Column("client", "Client", "text", "COALESCE(a.client_name, '')", null),
                        new Column("source", "Source", "text", "COALESCE(a.booking_source, 'unknown')", null),
                        new Column("payment_status", "Payment", "text", "COALESCE(a.payment_status, '')", null),
                        new Column("price", "Price", "money", "a.price", null),
                        new Column("bookings", "Bookings", "number", null, "COUNT(*)"),
                        new Column("revenue", "Revenue", "money", null,
                                "COALESCE(SUM(a.price) FILTER (WHERE a.status NOT IN ('CANCELLED', 'NO_SHOW')), 0)"),
                        new Column("cancelled", "Cancelled", "number", null, "COUNT(*) FILTER (WHERE a.status = 'CANCELLED')"),
                        new Column("no_shows", "No-shows", "number", null, "COUNT(*) FILTER (WHERE a.status = 'NO_SHOW')")),
                dims(day("a.appointment_date"), week("a.appointment_date"), month("a.appointment_date"),
                        new Dim("staff", "Staff", "text", STAFF_EXPR),
                        new Dim("service", "Service", "text", SERVICE_EXPR)),
                null, APPT_FILTERS, BOOKING_STATUSES, BOOKING_SOURCES));

        m.put("sales", new Dataset("sales", "Sales", "sales s "
                + "LEFT JOIN staff st ON st.id = s.staff_id AND st.business_id = s.business_id",
                "s.business_id = ?", "s.sale_date",
                cols(
                        new Column("date", "Date", "date", "s.sale_date", null),
                        new Column("staff", "Staff", "text", STAFF_EXPR, null),
                        new Column("client", "Client", "text", "COALESCE(s.client_name, '')", null),
                        new Column("payment_method", "Payment method", "text", "COALESCE(s.payment_method, '')", null),
                        new Column("status", "Status", "text", "s.status", null),
                        new Column("subtotal", "Subtotal", "money", "s.subtotal", "COALESCE(SUM(s.subtotal) FILTER (WHERE s.status <> 'CANCELLED'), 0)"),
                        new Column("discount", "Discount", "money", "COALESCE(s.discount_amount, 0)",
                                "COALESCE(SUM(COALESCE(s.discount_amount, 0)) FILTER (WHERE s.status <> 'CANCELLED'), 0)"),
                        new Column("tips", "Tips", "money", "COALESCE(s.tip_amount, 0)",
                                "COALESCE(SUM(COALESCE(s.tip_amount, 0)) FILTER (WHERE s.status <> 'CANCELLED'), 0)"),
                        new Column("total", "Total", "money", "s.total", "COALESCE(SUM(s.total) FILTER (WHERE s.status <> 'CANCELLED'), 0)"),
                        new Column("sales", "Sales", "number", null, "COUNT(*) FILTER (WHERE s.status <> 'CANCELLED')")),
                dims(day("s.sale_date"), week("s.sale_date"), month("s.sale_date"),
                        new Dim("staff", "Staff", "text", STAFF_EXPR)),
                null, Map.of(FilterKind.STAFF, "s.staff_id = ?", FilterKind.STATUS, "s.status"),
                SALE_STATUSES, Set.of()));

        m.put("clients", new Dataset("clients", "Clients", "clients c",
                "c.business_id = ? AND COALESCE(c.status, 'ACTIVE') <> 'DELETED'", "c.created_at::date",
                cols(
                        new Column("name", "Name", "text", "TRIM(c.first_name || ' ' || COALESCE(c.last_name, ''))", null),
                        new Column("city", "City", "text", "COALESCE(c.city, '')", null),
                        new Column("status", "Status", "text", "COALESCE(c.status, 'ACTIVE')", null),
                        new Column("created", "Added", "date", "c.created_at::date", null),
                        new Column("visits", "Visits", "number",
                                "(SELECT COUNT(*) FROM appointments x WHERE x.business_id = c.business_id "
                                        + "AND x.client_id = c.id AND x.status <> 'CANCELLED')", null),
                        new Column("clients", "Clients", "number", null, "COUNT(*)")),
                dims(day("c.created_at::date"), week("c.created_at::date"), month("c.created_at::date"),
                        new Dim("status", "Status", "text", "COALESCE(c.status, 'ACTIVE')")),
                null, Map.of(FilterKind.STATUS, "COALESCE(c.status, 'ACTIVE')"), CLIENT_STATUSES, Set.of()));

        m.put("staff_performance", new Dataset("staff_performance", "Staff performance",
                "appointments a JOIN staff st ON st.id = a.staff_id AND st.business_id = a.business_id "
                        + "LEFT JOIN services sv ON sv.id = a.service_id AND sv.business_id = a.business_id",
                "a.business_id = ?", "a.appointment_date",
                cols(
                        new Column("staff", "Staff", "text", "st.name", null),
                        new Column("bookings", "Bookings", "number", null, "COUNT(*)"),
                        new Column("completed", "Completed", "number", null, "COUNT(*) FILTER (WHERE a.status = 'COMPLETED')"),
                        new Column("cancelled", "Cancelled", "number", null, "COUNT(*) FILTER (WHERE a.status = 'CANCELLED')"),
                        new Column("no_shows", "No-shows", "number", null, "COUNT(*) FILTER (WHERE a.status = 'NO_SHOW')"),
                        new Column("revenue", "Revenue", "money", null,
                                "COALESCE(SUM(a.price) FILTER (WHERE a.status = 'COMPLETED'), 0)")),
                dims(new Dim("staff", "Staff", "text", "st.name"),
                        day("a.appointment_date"), week("a.appointment_date"), month("a.appointment_date")),
                "staff", APPT_FILTERS, BOOKING_STATUSES, BOOKING_SOURCES));

        DATASETS = java.util.Collections.unmodifiableMap(m);
    }

    /** The catalogue the hub builds its picker from: keys and labels only, never SQL. */
    public static List<Map<String, Object>> describe() {
        return DATASETS.values().stream().map(d -> {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("key", d.key());
            o.put("label", d.label());
            o.put("columns", d.columns().values().stream().map(c -> {
                Map<String, Object> cm = new LinkedHashMap<>();
                cm.put("key", c.key());
                cm.put("label", c.label());
                cm.put("type", c.type());
                cm.put("rowLevel", c.rowExpr() != null);
                cm.put("aggregate", c.aggExpr() != null);
                return cm;
            }).toList());
            o.put("groupBys", d.groupBys().values().stream().map(g -> Map.of("key", g.key(), "label", g.label())).toList());
            o.put("defaultGroupBy", d.defaultGroupBy());
            o.put("filters", d.filterExprs().keySet().stream().map(k -> k.name().toLowerCase(java.util.Locale.ROOT)).sorted().toList());
            o.put("statuses", d.statuses().stream().sorted().toList());
            o.put("sources", d.sources().stream().sorted().toList());
            return o;
        }).toList();
    }
}
