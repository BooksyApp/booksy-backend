package com.booksy.reports.service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.reports.service.ReportCatalog.Column;
import com.booksy.reports.service.ReportCatalog.Dataset;
import com.booksy.reports.service.ReportCatalog.Dim;
import com.booksy.reports.service.ReportCatalog.FilterKind;

/**
 * FG-W5-07: turns a report request into one parameterised statement, using only SQL fragments from
 * {@link ReportCatalog}. The salon is always the first bind parameter. Every value (dates, ids,
 * statuses) is a bind parameter; every identifier comes from the catalogue by key, so an unknown
 * dataset, column, grouping, status or source is a 400 and never reaches the database.
 */
public final class ReportQueryBuilder {

    static final int MAX_ROWS = 5000;
    static final int MAX_RANGE_DAYS = 366;
    static final int MAX_COLUMNS = 12;

    private ReportQueryBuilder() {}

    /** What the caller asks for. Staff and service are internal ids, already checked to belong to the salon. */
    public record Request(String dataset, List<String> columns, String groupBy, LocalDate from, LocalDate to,
                          Long staffId, Long serviceId, List<String> statuses, List<String> sources) {}

    /** The statement, its bind values in order, and the output columns in order. */
    public record Query(String sql, List<Object> args, List<OutCol> columns) {}

    public record OutCol(String key, String label, String type) {}

    private static ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    public static Query build(long businessId, Request req, LocalDate today) {
        Dataset ds = req.dataset() == null ? null : ReportCatalog.DATASETS.get(req.dataset());
        if (ds == null) throw bad("Unknown dataset");

        String groupKey = req.groupBy() == null || req.groupBy().isBlank() ? ds.defaultGroupBy() : req.groupBy();
        Dim group = null;
        if (groupKey != null) {
            group = ds.groupBys().get(groupKey);
            if (group == null) throw bad("This dataset cannot be grouped by " + groupKey);
        }

        List<String> keys = req.columns() == null ? List.of() : req.columns();
        if (keys.isEmpty()) throw bad("Pick at least one column");
        if (keys.size() > MAX_COLUMNS) throw bad("Too many columns");
        Set<String> seen = new LinkedHashSet<>();
        List<Column> chosen = new ArrayList<>();
        for (String k : keys) {
            Column c = k == null ? null : ds.columns().get(k);
            if (c == null) throw bad("Unknown column: " + safe(k));
            if (seen.add(k)) chosen.add(c);
        }

        List<String> selects = new ArrayList<>();
        List<OutCol> out = new ArrayList<>();
        StringBuilder tail = new StringBuilder();
        if (group != null) {
            selects.add(group.expr());
            out.add(new OutCol(group.key(), group.label(), group.type()));
            boolean any = false;
            for (Column c : chosen) {
                if (c.key().equals(group.key())) continue;   // the grouping column is already first
                if (c.aggExpr() == null) {
                    throw bad("\"" + c.label() + "\" cannot be shown when the report is grouped");
                }
                selects.add(c.aggExpr());
                out.add(new OutCol(c.key(), c.label(), c.type()));
                any = true;
            }
            if (!any) throw bad("Pick at least one number to total (a count or an amount)");
            tail.append(" GROUP BY ").append(group.expr()).append(" ORDER BY ").append(group.expr());
        } else {
            for (Column c : chosen) {
                if (c.rowExpr() == null) throw bad("\"" + c.label() + "\" needs a grouping (day, week, month, staff or service)");
                selects.add(c.rowExpr());
                out.add(new OutCol(c.key(), c.label(), c.type()));
            }
            tail.append(" ORDER BY ").append(ds.dateExpr()).append(" DESC, 1");
        }

        LocalDate to = req.to() != null ? req.to() : today;
        LocalDate from = req.from() != null ? req.from() : to.minusDays(29);
        if (to.isBefore(from)) throw bad("The end date is before the start date");
        if (ChronoUnit.DAYS.between(from, to) > MAX_RANGE_DAYS) throw bad("The date range is at most 366 days");

        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT ");
        for (int i = 0; i < selects.size(); i++) {
            if (i > 0) sql.append(", ");
            sql.append(selects.get(i)).append(" AS c").append(i);
        }
        sql.append(" FROM ").append(ds.from()).append(" WHERE ").append(ds.scope());
        args.add(businessId);                                   // always first: the salon
        sql.append(" AND ").append(ds.dateExpr()).append(" BETWEEN ? AND ?");
        args.add(from);
        args.add(to);

        if (req.staffId() != null) {
            sql.append(" AND ").append(filter(ds, FilterKind.STAFF));
            args.add(req.staffId());
        }
        if (req.serviceId() != null) {
            sql.append(" AND ").append(filter(ds, FilterKind.SERVICE));
            args.add(req.serviceId());
        }
        addIn(sql, args, ds, FilterKind.STATUS, req.statuses(), ds.statuses());
        addIn(sql, args, ds, FilterKind.SOURCE, req.sources(), ds.sources());

        sql.append(tail).append(" LIMIT ").append(MAX_ROWS + 1);   // a constant of ours, not input
        return new Query(sql.toString(), List.copyOf(args), List.copyOf(out));
    }

    private static String filter(Dataset ds, FilterKind kind) {
        String expr = ds.filterExprs().get(kind);
        if (expr == null) throw bad("This dataset cannot be filtered by " + kind.name().toLowerCase(Locale.ROOT));
        return expr;
    }

    private static void addIn(StringBuilder sql, List<Object> args, Dataset ds, FilterKind kind,
                              List<String> values, Set<String> allowed) {
        if (values == null || values.isEmpty()) return;
        String expr = filter(ds, kind);
        List<String> clean = new ArrayList<>();
        for (String v : values) {
            String u = v == null ? "" : v.trim();
            String norm = kind == FilterKind.SOURCE ? u.toLowerCase(Locale.ROOT) : u.toUpperCase(Locale.ROOT);
            if (!allowed.contains(norm)) throw bad("Unknown " + kind.name().toLowerCase(Locale.ROOT) + ": " + safe(v));
            if (!clean.contains(norm)) clean.add(norm);
        }
        sql.append(" AND ").append(expr).append(" IN (");
        for (int i = 0; i < clean.size(); i++) sql.append(i > 0 ? ", ?" : "?");
        sql.append(")");
        args.addAll(clean);
    }

    /** A caller's string, shortened and stripped to something printable, for an error message. */
    private static String safe(String s) {
        if (s == null) return "(empty)";
        String t = s.replaceAll("[^\\p{L}\\p{N} _.:-]", "?");
        return t.length() > 40 ? t.substring(0, 40) : t;
    }
}
