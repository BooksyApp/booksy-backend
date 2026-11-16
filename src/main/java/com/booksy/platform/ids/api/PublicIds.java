package com.booksy.platform.ids.api;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Translates the public UUIDs clients send into the internal BIGINT ids the rest of the
 * backend works with, and back. The internal id never leaves the server; the public id never
 * enters a service or cache key.
 *
 * Tenant-scoped lookups throw {@link PublicIdNotFoundException} (404) both when the id does not
 * exist and when it belongs to another salon — never 403.
 */
public interface PublicIds {

    /** The internal id of a row of {@code kind} in salon {@code businessId}. */
    long resolve(PublicIdKind kind, UUID publicId, long businessId);

    /** Several at once (one query). Fails if ANY of them is missing or foreign. */
    Map<UUID, Long> resolveAll(PublicIdKind kind, Collection<UUID> publicIds, long businessId);

    /** The internal id of a salon. Not an authorization check: the tenant filter does that. */
    long resolveBusiness(UUID publicId);

    /**
     * Unscoped lookup, for kinds that are not tenant-scoped (users, child rows). The caller is
     * responsible for authorizing the row it gets back.
     */
    Optional<Long> find(PublicIdKind kind, UUID publicId);

    /** The public id of an internal row, for the rare response that cannot join. */
    UUID toPublic(PublicIdKind kind, long id);

    Map<Long, UUID> toPublicAll(PublicIdKind kind, Collection<Long> ids);

    /**
     * Phase 1 dual input: a plain number passes through as the internal id, a canonical UUID is
     * resolved inside {@code businessId}. Anything else is rejected with IllegalArgumentException.
     */
    default long resolveRef(PublicIdKind kind, String raw, long businessId) {
        IdRef ref = IdRef.parse(raw == null ? null : raw.trim());
        if (ref == null) throw new IllegalArgumentException("Not an id: " + raw);
        return ref.isUuid() ? resolve(kind, ref.uuid(), businessId) : ref.numeric();
    }
}
