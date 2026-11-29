package com.booksy.moderation.api;

import java.util.Set;

/**
 * Who a customer has blocked (Guideline 1.2). Feeds, reviews and messaging ask this to hide a
 * blocked author's content for that customer only. Ids are internal: businesses.id and users.id.
 */
public interface CustomerBlocksApi {

    /** The customer's blocks; {@link Blocks#NONE} when they have none. */
    Blocks forUser(long userId);

    /** Same, for the signed-in principal (the token subject, an email); NONE when null or unknown. */
    Blocks forPrincipal(String principal);

    /** True when the customer blocked this salon (it may not message them, they do not see it). */
    boolean salonBlocked(long userId, long businessId);

    /** No blocks at all: for tests and callers built without the moderation module. */
    static CustomerBlocksApi none() {
        return new CustomerBlocksApi() {
            @Override
            public Blocks forUser(long userId) {
                return Blocks.NONE;
            }

            @Override
            public Blocks forPrincipal(String principal) {
                return Blocks.NONE;
            }

            @Override
            public boolean salonBlocked(long userId, long businessId) {
                return false;
            }
        };
    }

    record Blocks(Set<Long> salons, Set<Long> users) {
        public static final Blocks NONE = new Blocks(Set.of(), Set.of());

        public boolean salon(long businessId) {
            return salons.contains(businessId);
        }

        public boolean user(Long userId) {
            return userId != null && users.contains(userId);
        }

        public boolean isEmpty() {
            return salons.isEmpty() && users.isEmpty();
        }
    }
}
