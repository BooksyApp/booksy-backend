package com.booksy.platform.ids.web;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * UUID migration guard (plan phase 3, brought forward into phase 2): finds internal numeric ids
 * in an outgoing JSON payload. A key named {@code id}, ending in {@code Id}/{@code _id}, or a
 * {@code *Ids}/{@code *_ids} array, whose value is a JSON integer is a leak. Strings (UUIDs,
 * refs) never are.
 */
public final class NumericIdScanner {

    private NumericIdScanner() {}

    /** Keys that end in "Id" but are not entity ids. Keep this list short and reviewed. */
    static final Set<String> ALLOWED = Set.of();

    /** JSON paths ($.items[0].staffId) of every numeric id in {@code node}; empty when clean. */
    public static List<String> leaks(JsonNode node, Set<String> extraAllowed) {
        List<String> out = new ArrayList<>();
        walk(node, "$", out, extraAllowed == null ? Set.of() : extraAllowed);
        return out;
    }

    static boolean isIdKey(String k) {
        return k.equals("id") || k.endsWith("Id") || k.endsWith("_id");
    }

    static boolean isIdListKey(String k) {
        return k.endsWith("Ids") || k.endsWith("_ids");
    }

    private static void walk(JsonNode n, String path, List<String> out, Set<String> extra) {
        if (n == null || out.size() >= 50) return;
        if (n.isObject()) {
            for (Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext(); ) {
                Map.Entry<String, JsonNode> e = it.next();
                String k = e.getKey();
                JsonNode v = e.getValue();
                String p = path + "." + k;
                boolean allowed = ALLOWED.contains(k) || extra.contains(k);
                if (!allowed && isIdKey(k) && v.isIntegralNumber()) {
                    out.add(p);
                } else if (!allowed && isIdListKey(k) && v.isArray()) {
                    for (int i = 0; i < v.size(); i++) {
                        if (v.get(i).isIntegralNumber()) {
                            out.add(p + "[" + i + "]");
                            break;
                        }
                    }
                } else {
                    walk(v, p, out, extra);
                }
            }
        } else if (n.isArray()) {
            for (int i = 0; i < n.size(); i++) walk(n.get(i), path + "[" + i + "]", out, extra);
        }
    }
}
