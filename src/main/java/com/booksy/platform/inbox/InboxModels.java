package com.booksy.platform.inbox;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Wire shapes of the unified back-office inbox (/api/admin/inbox). */
public final class InboxModels {

    private InboxModels() {}

    public record Who(String name, String email, UUID accountId, UUID businessId) {}

    public record NextAction(String key, String label) {}

    public record Item(String id, String type, String title, String subtitle, Who who, Instant createdAt, long ageMinutes,
                       Integer slaMinutes, String slaState, String severity, String status, NextAction nextAction,
                       @com.fasterxml.jackson.annotation.JsonProperty("unclaimed_days") Integer unclaimedDays) {}

    public record Ctx(String label, String value) {}

    public record Recommended(String key, String label, String consequence) {}

    /** One choice of a select field. */
    public record Opt(String value, String label) {}

    /** One input of an action form (type: text, select, email, tel, textarea); {@code value} is the prefilled default. */
    public record Field(String name, String label, String type, boolean required, List<Opt> options, String value) {}

    /** {@code consequence} is the plain-language line shown before the button; {@code fields} are extra inputs (empty for most). */
    public record ActionDef(String key, String label, boolean danger, boolean needsReason, boolean needsNote, String consequence,
                            List<Field> fields) {}

    /** {@code filters} are counts of named views of a type (e.g. REVIEW "contact"), only filled when that type is asked for. */
    public record Counts(Map<String, Long> byType, long open, long late, Map<String, Long> filters) {}

    public record Listing(List<Item> items, Counts counts, String nextCursor) {}

    public record Detail(Item item, String body, List<Ctx> context, Recommended recommendedAction, List<ActionDef> actions,
                         List<Map<String, Object>> history) {}

    public record ActionRequest(String action, String reason, String note, Map<String, Object> params) {}

    public record ActionResult(boolean ok, String message) {}

    public record BulkRequest(List<String> ids, String action, String reason) {}

    public record BulkItemResult(String id, boolean ok, String message) {}

    public record BulkResult(int ok, int failed, List<BulkItemResult> results) {}

    /** A bulk-capable action of one type, as offered to the list's selection bar. */
    public record BulkDef(String type, String key, String label, boolean danger, boolean needsReason) {}

    /** Who is acting: the signed-in admin's e-mail and (when the edge sent it) user id. */
    public record Actor(String email, Long userId) {}

    /** An action plus the old page's own endpoint it mirrors, so {@code AdminAccess} decides who may press it. */
    public record Spec(ActionDef def, String method, String path) {}

    /** What the detail pane shows beyond the list row. */
    public record Extras(String body, List<Ctx> context, Recommended recommended, List<Spec> actions,
                         List<Map<String, Object>> history) {}

    /** One source row before public ids are resolved and the SLA is computed. */
    public static final class Raw {
        public String type;
        public String id;
        public String title;
        public String subtitle;
        public String name;
        public String email;
        public Long userId;
        public Long businessId;
        public Instant createdAt;
        public Instant slaFrom;
        public Integer slaMinutes;
        public String severity = "medium";
        public String bucket = "OPEN";
        public String nextKey;
        public String nextLabel;
        public final Map<String, Object> a = new HashMap<>();
    }
}
