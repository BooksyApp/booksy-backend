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
                       Integer slaMinutes, String slaState, String severity, String status, NextAction nextAction) {}

    public record Ctx(String label, String value) {}

    public record Recommended(String key, String label, String consequence) {}

    public record ActionDef(String key, String label, boolean danger, boolean needsReason, boolean needsNote) {}

    public record Counts(Map<String, Long> byType, long open, long late) {}

    public record Listing(List<Item> items, Counts counts, String nextCursor) {}

    public record Detail(Item item, String body, List<Ctx> context, Recommended recommendedAction, List<ActionDef> actions,
                         List<Map<String, Object>> history) {}

    public record ActionRequest(String action, String reason, String note) {}

    public record ActionResult(boolean ok, String message) {}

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
