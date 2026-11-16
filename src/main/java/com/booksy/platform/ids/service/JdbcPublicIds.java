package com.booksy.platform.ids.service;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIdNotFoundException;
import com.booksy.platform.ids.api.PublicIds;

/**
 * {@link PublicIds} over the shared database. Table and column names come only from
 * {@link PublicIdKind} (the allowlist), never from input. A row's (id, tenant) pair never
 * changes, so positive lookups are cached; misses are not, so a just-created row resolves.
 */
@Component
public class JdbcPublicIds implements PublicIds {

    /** id + tenant of one row; tenant is null for kinds that are not tenant-scoped. */
    record Row(long id, Long tenant) {}

    private final JdbcTemplate jdbc;

    private final Cache<String, Row> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(10))
            .maximumSize(50_000)
            .build();

    /** id → public_id, also immutable. Serializing an entity list hits this, not the database. */
    private final Cache<String, UUID> reverse = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(30))
            .maximumSize(200_000)
            .build();

    public JdbcPublicIds(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long resolve(PublicIdKind kind, UUID publicId, long businessId) {
        requireScoped(kind);
        Row row = lookup(kind, publicId);
        if (row == null || row.tenant() == null || row.tenant() != businessId) {
            throw new PublicIdNotFoundException(kind, publicId);
        }
        return row.id();
    }

    @Override
    public Map<UUID, Long> resolveAll(PublicIdKind kind, Collection<UUID> publicIds, long businessId) {
        requireScoped(kind);
        Map<UUID, Long> out = new HashMap<>();
        if (publicIds == null || publicIds.isEmpty()) return out;
        Set<UUID> wanted = new LinkedHashSet<>(publicIds);
        String sql = "SELECT public_id, id FROM " + kind.table() + " WHERE " + kind.scopeColumn()
                + " = ? AND public_id = ANY (?)";
        jdbc.query(con -> {
            var ps = con.prepareStatement(sql);
            ps.setLong(1, businessId);
            ps.setArray(2, con.createArrayOf("uuid", wanted.toArray()));
            return ps;
        }, rs -> {
            out.put(rs.getObject(1, UUID.class), rs.getLong(2));
        });
        for (UUID u : wanted) {
            if (!out.containsKey(u)) throw new PublicIdNotFoundException(kind, u);
        }
        return out;
    }

    @Override
    public long resolveBusiness(UUID publicId) {
        Row row = lookup(PublicIdKind.BUSINESS, publicId);
        if (row == null) throw new PublicIdNotFoundException(PublicIdKind.BUSINESS, publicId);
        return row.id();
    }

    @Override
    public Optional<Long> find(PublicIdKind kind, UUID publicId) {
        Row row = lookup(kind, publicId);
        return row == null ? Optional.empty() : Optional.of(row.id());
    }

    @Override
    public UUID toPublic(PublicIdKind kind, long id) {
        UUID cached = reverse.getIfPresent(kind.name() + ":" + id);
        if (cached != null) return cached;
        UUID u = jdbc.query("SELECT public_id FROM " + kind.table() + " WHERE id = ?",
                rs -> rs.next() ? rs.getObject(1, UUID.class) : null, id);
        if (u == null) throw new IllegalStateException(kind + " " + id + " has no public id");
        reverse.put(kind.name() + ":" + id, u);
        return u;
    }

    @Override
    public Map<Long, UUID> toPublicAll(PublicIdKind kind, Collection<Long> ids) {
        Map<Long, UUID> out = new HashMap<>();
        if (ids == null || ids.isEmpty()) return out;
        List<Long> missing = new java.util.ArrayList<>();
        for (Long id : new LinkedHashSet<>(ids)) {
            if (id == null) continue;
            UUID cached = reverse.getIfPresent(kind.name() + ":" + id);
            if (cached != null) out.put(id, cached);
            else missing.add(id);
        }
        if (missing.isEmpty()) return out;
        String sql = "SELECT id, public_id FROM " + kind.table() + " WHERE id = ANY (?)";
        jdbc.query(con -> {
            var ps = con.prepareStatement(sql);
            ps.setArray(1, con.createArrayOf("bigint", missing.toArray()));
            return ps;
        }, rs -> {
            long id = rs.getLong(1);
            UUID u = rs.getObject(2, UUID.class);
            out.put(id, u);
            reverse.put(kind.name() + ":" + id, u);
        });
        return out;
    }

    private Row lookup(PublicIdKind kind, UUID publicId) {
        if (publicId == null) return null;
        String key = kind.name() + ":" + publicId;
        Row cached = cache.getIfPresent(key);
        if (cached != null) return cached;
        String tenantCol = kind.tenantScoped() ? kind.scopeColumn() : "NULL::bigint";
        Row row = jdbc.query("SELECT id, " + tenantCol + " FROM " + kind.table() + " WHERE public_id = ?",
                JdbcPublicIds::readRow, publicId);
        if (row != null) cache.put(key, row);
        return row;
    }

    /**
     * The tenant column is int4 on some tables (clients) and int8 on others: getObject(.., Long)
     * throws on int4, so read it as a long and check for NULL.
     */
    static Row readRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        if (!rs.next()) return null;
        long id = rs.getLong(1);
        long tenant = rs.getLong(2);
        return new Row(id, rs.wasNull() ? null : tenant);
    }

    private static void requireScoped(PublicIdKind kind) {
        if (!kind.tenantScoped()) {
            throw new IllegalStateException(kind + " is not tenant-scoped; resolve it through its parent");
        }
    }
}
