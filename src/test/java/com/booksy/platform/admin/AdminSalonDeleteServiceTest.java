package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.storage.ImageStorage;
import com.booksy.platform.web.CodedStatusException;

/** No database: JdbcTemplate is a scripted fake that answers by SQL text and records every write. */
class AdminSalonDeleteServiceTest {

    private final Map<String, Integer> counts = new HashMap<>();
    private final List<String> writes = new ArrayList<>();
    private boolean suspended;
    private PlatformAdminService admin;
    private PlatformSupportService support;
    private AdminSalonDeleteService service;

    @BeforeEach
    void setUp() {
        suspended = true;
        counts.clear();
        writes.clear();
        JdbcTemplate jdbc = mock(JdbcTemplate.class, this::answer);
        admin = mock(PlatformAdminService.class);
        support = mock(PlatformSupportService.class);
        service = new AdminSalonDeleteService(jdbc, admin, support, mock(ImageStorage.class));
    }

    private Object answer(InvocationOnMock inv) {
        String method = inv.getMethod().getName();
        Object[] a = inv.getArguments();
        String sql = a.length > 0 && a[0] instanceof String s ? s : "";
        switch (method) {
            case "update":
                writes.add(sql);
                return 1;
            case "queryForObject":
                for (Map.Entry<String, Integer> e : counts.entrySet()) {
                    if (sql.contains(e.getKey())) return e.getValue();
                }
                return 0;
            case "queryForList":
                if (sql.startsWith("SELECT id, name, suspended_at")) {
                    Map<String, Object> b = new HashMap<>();
                    b.put("id", 60L);
                    b.put("name", "Feyz Studio");
                    b.put("suspended", suspended);
                    b.put("owner_id", 213L);
                    return List.of(b);
                }
                if (sql.contains("information_schema.columns")) {
                    return List.of(col("business_hours", "business_id"), col("appointments", "business_id"),
                            col("reviews", "business_id"), col("staff", "business_id"), col("services", "business_id"),
                            col("assisted_salons", "business_id"), col("funnel_events", "business_id"),
                            col("audit_log", "business_id"), col("users", "business_id"),
                            col("staff_working_hours", "staff_id"), col("appointments", "staff_id"));
                }
                if (sql.startsWith("SELECT cover_image_url")) {
                    // The real driver returns one row whose value is NULL for a salon with no cover image.
                    return java.util.Arrays.asList((String) null);
                }
                if (sql.startsWith("SELECT email, role")) {
                    Map<String, Object> u = new HashMap<>();
                    u.put("email", "owner@example.com");
                    u.put("role", "BUSINESS_OWNER");
                    return List.of(u);
                }
                return List.of();
            default:
                return null;
        }
    }

    private static Map<String, Object> col(String table, String column) {
        Map<String, Object> m = new HashMap<>();
        m.put("table_name", table);
        m.put("column_name", column);
        return m;
    }

    @Test
    void refusesWhenAppointmentsExistInAnyStatus() {
        counts.put("FROM appointments WHERE business_id", 2);
        assertThatThrownBy(() -> service.delete("admin@x", 60, "Feyz Studio"))
                .isInstanceOfSatisfying(CodedStatusException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(409);
                    assertThat(e.getReason()).contains("Rezervasiyalar: 2");
                });
        assertThat(writes).isEmpty();
        verify(support, never()).deleteCustomer(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.any());
    }

    @Test
    void refusesWhenStaffHaveBookingsEvenIfBusinessRowsAreGone() {
        counts.put("FROM appointments WHERE staff_id", 1);
        assertThatThrownBy(() -> service.delete("admin@x", 60, "Feyz Studio"))
                .isInstanceOf(CodedStatusException.class);
        assertThat(writes).isEmpty();
    }

    @Test
    void refusesWhenSalonIsNotSuspended() {
        suspended = false;
        assertThatThrownBy(() -> service.delete("admin@x", 60, "Feyz Studio"))
                .isInstanceOfSatisfying(CodedStatusException.class,
                        e -> assertThat(e.getReason()).contains("Əvvəl salonu gizlət/ləğv et"));
        assertThat(writes).isEmpty();
    }

    @Test
    void refusesWhenOwnerHasAnotherSalon() {
        counts.put("owner_id = ? AND id <> ?", 1);
        assertThat(service.preview(60)).containsEntry("canDelete", false);
        assertThatThrownBy(() -> service.delete("admin@x", 60, "Feyz Studio")).isInstanceOf(CodedStatusException.class);
    }

    @Test
    void wrongConfirmNameIsA400AndNothingIsWritten() {
        for (String bad : new String[] {null, "", "feyz studio", "Feyz Studio "}) {
            assertThatThrownBy(() -> service.delete("admin@x", 60, bad))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        }
        assertThat(writes).isEmpty();
    }

    @Test
    void successDeletesChildrenBeforeParentsThenTheSalonThenTheOwner() {
        counts.put("COUNT(*) FROM business_hours WHERE business_id", 7);
        counts.put("COUNT(*) FROM staff WHERE business_id", 1);
        counts.put("FROM staff_working_hours", 7);
        counts.put("FROM assisted_salons WHERE business_id", 1);

        Map<String, Object> out = service.delete("admin@x", 60, "Feyz Studio");

        assertThat(out).containsEntry("deleted", true).containsEntry("ownerErased", true);
        List<String> tables = new ArrayList<>();
        for (String w : writes) tables.add(w.replaceAll("^(DELETE FROM|UPDATE) (\\w+).*", "$2"));
        assertThat(tables).containsExactly("staff_working_hours", "service_staff_assignments", "funnel_events",
                "business_hours", "services", "staff", "assisted_salons", "businesses");
        assertThat(tables.indexOf("staff_working_hours")).isLessThan(tables.indexOf("staff"));
        assertThat(tables.indexOf("services")).isLessThan(tables.indexOf("staff"));
        assertThat(tables.indexOf("staff")).isLessThan(tables.indexOf("businesses"));
        assertThat(writes.get(tables.indexOf("funnel_events"))).startsWith("UPDATE funnel_events SET business_id = NULL");
        verify(support).deleteCustomer("admin@x", 213L, "salon deleted: Feyz Studio");
        verify(admin).audit(org.mockito.ArgumentMatchers.eq("admin@x"), org.mockito.ArgumentMatchers.eq("business.delete"),
                org.mockito.ArgumentMatchers.eq("business"), org.mockito.ArgumentMatchers.eq("60"),
                org.mockito.ArgumentMatchers.contains("Feyz Studio"));
    }

    @Test
    void auditTrailTablesAreNeverTouched() {
        counts.put("FROM audit_log", 6);
        service.delete("admin@x", 60, "Feyz Studio");
        assertThat(writes).noneMatch(w -> w.contains("audit_log"));
    }

    @Test
    void previewListsSetupCountsAndBlockers() {
        counts.put("COUNT(*) FROM business_hours WHERE business_id", 7);
        counts.put("FROM reviews WHERE business_id", 3);
        Map<String, Object> p = service.preview(60);
        assertThat(p).containsEntry("canDelete", false);
        assertThat(p.get("blockers").toString()).contains("Rəylər: 3");
        assertThat(p.get("willDelete").toString()).contains("İş saatları").contains("count=7");
    }
}
