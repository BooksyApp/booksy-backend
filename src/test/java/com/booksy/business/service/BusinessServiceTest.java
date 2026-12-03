package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.business.dto.BranchCreateRequest;
import com.booksy.business.dto.BusinessCreateRequest;
import com.booksy.business.dto.BusinessUpdateRequest;

/** #72: BusinessService now takes typed DTOs; the defaulting / address assembly moved here. */
class BusinessServiceTest {

    private JdbcTemplate jdbc;
    private BusinessService svc;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        // No location in these requests' sense of the word: the resolver says "cannot tell".
        svc = new BusinessService(jdbc, org.mockito.Mockito.mock(BusinessCountryResolver.class));
        // getBusinessById(...) at the end of the create/update paths
        when(jdbc.queryForList(contains("FROM businesses WHERE id = ?"), anyLong()))
                .thenReturn(List.of(Map.of("id", 5L, "name", "X")));
        when(jdbc.queryForObject(contains("INSERT INTO businesses"), eq(Long.class), any(Object[].class)))
                .thenReturn(5L);
    }

    /** The active catalog: slug or name (any case) -> {slug, name}. */
    private void stubCatalog() {
        Map<String, String> names = Map.of("barbershop", "Barbershop", "hair-salon", "Hair salon",
                "nail-salon", "Nail salon", "massage", "Massage", "skin-care", "Skin care", "makeup", "Make-up");
        when(jdbc.queryForList(contains("FROM business_categories"),
                org.mockito.ArgumentMatchers.<Object>any(), org.mockito.ArgumentMatchers.<Object>any()))
                .thenAnswer(inv -> {
                    Object first = inv.getArgument(1);
                    String t = first.toString().toLowerCase();
                    return names.entrySet().stream()
                            .filter(e -> e.getKey().equals(t) || e.getValue().toLowerCase().equals(t))
                            .map(e -> Map.<String, Object>of("slug", e.getKey(), "name", e.getValue()))
                            .toList();
                });
    }

    private static BusinessCreateRequest create(String legacy, List<String> categories) {
        return new BusinessCreateRequest(null, "X", legacy, "1 St", "Baku", "AZ", "555", null, null, null, null, null,
                categories);
    }

    private void assertBad(Runnable r, String messageStart) {
        org.assertj.core.api.Assertions.assertThatThrownBy(r::run)
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(400);
                    assertThat(e.getReason()).startsWith(messageStart);
                });
    }

    @Test
    void createWithThreeCategoriesStoresThePrimaryNameAndOrderedLinks() {
        stubCatalog();

        svc.createBusiness(create(null, List.of("barbershop", "Hair salon", "massage")), "42");

        // businesses.category = the primary's name, for installed apps
        verify(jdbc).queryForObject(contains("INSERT INTO businesses"), eq(Long.class),
                eq("X"), eq(42L), eq("Barbershop"), eq("1 St, Baku, AZ"), eq(null), eq(null), eq("555"),
                eq(null), eq(null), eq(null), eq("AZ"));
        verify(jdbc).update(contains("DELETE FROM business_category_links"), eq(5L));
        verify(jdbc).update(contains("INSERT INTO business_category_links"), eq(5L), eq("barbershop"), eq(0));
        verify(jdbc).update(contains("INSERT INTO business_category_links"), eq(5L), eq("hair-salon"), eq(1));
        verify(jdbc).update(contains("INSERT INTO business_category_links"), eq(5L), eq("massage"), eq(2));
    }

    @Test
    void createWithOnlyTheLegacyCategoryIsOneLink() {
        stubCatalog();

        svc.createBusiness(create("Barbershop", null), "42");

        verify(jdbc).update(contains("INSERT INTO business_category_links"), eq(5L), eq("barbershop"), eq(0));
        verify(jdbc, org.mockito.Mockito.never())
                .update(contains("INSERT INTO business_category_links"), eq(5L), any(), eq(1));
    }

    @Test
    void anUnknownOrInactiveSlugIsA400AndNothingIsWritten() {
        stubCatalog();

        assertBad(() -> svc.createBusiness(create(null, List.of("barbershop", "not-a-category")), "42"),
                "Naməlum və ya aktiv olmayan kateqoriya");
        verify(jdbc, org.mockito.Mockito.never()).queryForObject(contains("INSERT INTO businesses"), eq(Long.class),
                any(Object[].class));
    }

    @Test
    void noCategoryAtAllAndMoreThanFiveAreRefused() {
        stubCatalog();

        assertBad(() -> svc.createBusiness(create(null, null), "42"), "Ən azı bir kateqoriya");
        assertBad(() -> svc.createBusiness(create(null, List.of()), "42"), "Ən azı bir kateqoriya");
        assertBad(() -> svc.createBusiness(create(null, List.of("barbershop", "hair-salon", "nail-salon", "massage",
                "skin-care", "makeup")), "42"), "Ən çox 5 kateqoriya");
    }

    @Test
    void duplicatesCollapseKeepingTheFirstPosition() {
        stubCatalog();

        svc.createBusiness(create(null, List.of("barbershop", "Barbershop", "massage", "BARBERSHOP")), "42");

        verify(jdbc).update(contains("INSERT INTO business_category_links"), eq(5L), eq("barbershop"), eq(0));
        verify(jdbc).update(contains("INSERT INTO business_category_links"), eq(5L), eq("massage"), eq(1));
        verify(jdbc, org.mockito.Mockito.times(2)).update(contains("INSERT INTO business_category_links"),
                any(Object[].class));
    }

    @Test
    void updateWithCategoriesReplacesTheLinksAndMovesThePrimaryName() {
        stubCatalog();

        svc.updateBusiness(5L, new BusinessUpdateRequest(null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, List.of("massage", "nail-salon")));

        verify(jdbc).update(contains("UPDATE businesses SET name=COALESCE(?,name), category=COALESCE(?,category)"),
                any(Object[].class));
        verify(jdbc).update(contains("DELETE FROM business_category_links"), eq(5L));
        verify(jdbc).update(contains("INSERT INTO business_category_links"), eq(5L), eq("massage"), eq(0));
        verify(jdbc).update(contains("INSERT INTO business_category_links"), eq(5L), eq("nail-salon"), eq(1));
    }

    @Test
    void anOldHubEchoingTheCurrentPrimaryLeavesTheLinksAlone() {
        stubCatalog();
        when(jdbc.queryForList(contains("SELECT category FROM businesses"), eq(String.class), eq(5L)))
                .thenReturn(List.of("Barbershop"));

        svc.updateBusiness(5L, new BusinessUpdateRequest("New name", "Barbershop", null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

        verify(jdbc, org.mockito.Mockito.never()).update(contains("business_category_links"), any(Object[].class));
    }

    @Test
    void createDefaultsNameAndFallsBackToCallerHeaderForOwner() {
        stubCatalog();
        var req = new BusinessCreateRequest(null, null, "barbershop", "1 St", "Baku", "AZ", "555", null, null);

        svc.createBusiness(req, "  42 ");

        // INSERT args: name, ownerId, category, fullAddress, latitude, longitude, phone
        verify(jdbc).queryForObject(contains("INSERT INTO businesses"), eq(Long.class),
                eq("My Business"), eq(42L), eq("Barbershop"), eq("1 St, Baku, AZ"), eq(null), eq(null), eq("555"), eq(null), eq(null), eq(null), eq("AZ"));
        // #113 backfill of users.business_id runs when an owner is resolved
        verify(jdbc).update(contains("UPDATE users SET business_id"), eq(5L), eq(42L));
    }

    @Test
    void createWithoutCategoryIsRejected() {
        var req = new BusinessCreateRequest(null, "X", " ", "1 St", "Baku", "AZ", "555", null, null);
        org.junit.jupiter.api.Assertions.assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> svc.createBusiness(req, "42"));
    }

    @Test
    void updatePassesNullsThroughForCoalesce() {
        // name, category, address, city, country, phone, website, description,
        // latitude, longitude, depositPercent, cancellationWindowHours, lateCancellationFee,
        // coverImageUrl, currency, taxRate
        svc.updateBusiness(5L, new BusinessUpdateRequest("New name", null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

        verify(jdbc).update(contains("UPDATE businesses SET name=COALESCE(?,name)"),
                eq("New name"), eq(null), eq(null), eq(null), eq(null), eq(null),
                eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null),
                eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(5L));
    }

    @Test
    void updateFoldsCityAndCountryIntoAddressOnlyWhenAddressPresent() {
        svc.updateBusiness(5L, new BusinessUpdateRequest(null, null, "1 St", "Baku", "AZ",
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

        // fullAddress (3rd bind param) is assembled the same way createBusiness() does
        verify(jdbc).update(contains("UPDATE businesses SET name=COALESCE(?,name)"),
                eq(null), eq(null), eq("1 St, Baku, AZ"), eq(null), eq(null), eq(null),
                eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq("AZ"), eq(5L));
    }

    @Test
    void updateDropsBareCityWithNoAddress() {
        // #6 (salon-hub): a city/country with no address must not clobber an existing
        // address with just ", City, Country".
        svc.updateBusiness(5L, new BusinessUpdateRequest(null, null, null, "Baku", "AZ",
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

        verify(jdbc).update(contains("UPDATE businesses SET name=COALESCE(?,name)"),
                eq(null), eq(null), eq(null), eq(null), eq(null), eq(null),
                eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq("AZ"), eq(5L));
    }

    @Test
    void updateWritesLatitudeAndLongitude() {
        svc.updateBusiness(5L, new BusinessUpdateRequest(null, null, null, null, null,
                null, null, null, 40.4093, 49.8671, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

        verify(jdbc).update(contains("latitude=COALESCE(?,latitude)"),
                eq(null), eq(null), eq(null), eq(null), eq(null), eq(null),
                eq(40.4093), eq(49.8671), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(5L));
    }

    @Test
    void updateWritesDepositAndCancellationPolicy() {
        svc.updateBusiness(5L, new BusinessUpdateRequest(null, null, null, null, null, null, null, null,
                null, null, new java.math.BigDecimal("20"), 24, new java.math.BigDecimal("15.00"), null, null, null, null, null, null, null, null, null, null, null, null));

        verify(jdbc).update(contains("deposit_percent=COALESCE(?,deposit_percent)"),
                eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null),
                eq(new java.math.BigDecimal("20")), eq(24), eq(new java.math.BigDecimal("15.00")),
                eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(null), eq(5L));
    }

    @Test
    void updateAddressPartsSetClearAndUntouched() {
        var set = new BusinessUpdateRequest(null, null, null, null, "Azərbaycan", null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, " 12A ", "5", " AZ1000 ");
        assertThat(set.buildingNumber()).isEqualTo("12A");
        svc.updateBusiness(5L, set);
        var clear = new BusinessUpdateRequest(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, "", "  ", "");
        assertThat(clear.buildingNumber()).isEmpty();
        svc.updateBusiness(5L, clear);
        svc.updateBusiness(5L, new BusinessUpdateRequest(null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null));

        var binds = org.mockito.Mockito.mockingDetails(jdbc).getInvocations().stream()
                .filter(inv -> inv.getMethod().getName().equals("update")
                        && String.valueOf(inv.getRawArguments()[0]).contains("building_number=NULLIF"))
                .map(inv -> (Object[]) inv.getRawArguments()[1])
                .toList();
        assertThat(binds).hasSize(3);
        // last 5 binds: building, apartment, zip, country, id
        assertThat(java.util.Arrays.asList(binds.get(0)).subList(binds.get(0).length - 5, binds.get(0).length - 1))
                .containsExactly("12A", "5", "AZ1000", "Azərbaycan");
        assertThat(java.util.Arrays.asList(binds.get(1)).subList(binds.get(1).length - 5, binds.get(1).length - 1))
                .containsExactly("", "", "", null);
        assertThat(java.util.Arrays.asList(binds.get(2)).subList(binds.get(2).length - 5, binds.get(2).length - 1))
                .containsExactly(null, null, null, null);
    }

    @Test
    void branchDefaultsNameToBranch() {
        when(jdbc.queryForObject(contains("SELECT ?, owner_id, 'BRANCH'"), eq(Long.class), any(Object[].class)))
                .thenReturn(9L);
        when(jdbc.queryForList(contains("FROM businesses WHERE id = ?"), eq(9L)))
                .thenReturn(List.of(Map.of("id", 9L)));

        Map<String, Object> dto = svc.createBranch(5L, new BranchCreateRequest(null, "2 Ave", null, null, null, null, null));

        assertThat(dto).containsEntry("businessId", 5L);
        verify(jdbc).queryForObject(contains("SELECT ?, owner_id, 'BRANCH'"), eq(Long.class),
                eq("Branch"), eq("2 Ave"), eq(null), eq(null), eq(null), eq(5L));
    }

    @Test
    void createBranchStampsTheRealParentBusinessIdColumn() {
        // #285: the insert must carry parent_business_id, not just the fragile
        // category='BRANCH' marker.
        when(jdbc.queryForObject(contains("SELECT ?, owner_id, 'BRANCH'"), eq(Long.class), any(Object[].class)))
                .thenReturn(9L);
        when(jdbc.queryForList(contains("FROM businesses WHERE id = ?"), eq(9L)))
                .thenReturn(List.of(Map.of("id", 9L)));

        svc.createBranch(5L, new BranchCreateRequest(null, "2 Ave", null, null, null, null, null));

        org.mockito.ArgumentCaptor<String> sql = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jdbc).queryForObject(sql.capture(), eq(Long.class), any(Object[].class));
        assertThat(sql.getValue()).contains("parent_business_id");
    }

    @Test
    void getBranchesQueriesTheRealParentBusinessIdColumnNotTheOwnerIdInference() {
        // #285: must no longer rely on "category='BRANCH' AND owner_id = parent.owner_id".
        when(jdbc.queryForList(contains("WHERE b.parent_business_id = ?"), eq(5L)))
                .thenReturn(List.of(Map.of("id", 9L, "name", "Branch A")));

        List<Map<String, Object>> branches = svc.getBranches(5L);

        assertThat(branches).hasSize(1);
        assertThat(branches.get(0)).containsEntry("businessId", 5L);
        verify(jdbc, org.mockito.Mockito.never()).queryForList(
                contains("owner_id = parent.owner_id"), any(Object[].class));
    }
}
