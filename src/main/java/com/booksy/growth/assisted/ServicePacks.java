package com.booksy.growth.assisted;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Preset service packs for assisted onboarding: a believable first price list for a Baku salon of each kind
 * (AZN), so the owner opens a finished page and only adjusts. Every pack has at least five services, the bar
 * the admin's "live" check uses.
 */
public final class ServicePacks {

    public record Item(String category, String name, int durationMin, String price, String priceType) {
        public BigDecimal priceValue() {
            return new BigDecimal(price);
        }
    }

    public record Pack(String key, String label, String businessCategory, List<Item> items) {}

    private static Item i(String c, String n, int d, String p) {
        return new Item(c, n, d, p, "FIXED");
    }

    private static Item from(String c, String n, int d, String p) {
        return new Item(c, n, d, p, "FROM");
    }

    public static final Map<String, Pack> ALL = new LinkedHashMap<>();

    static {
        add(new Pack("berber", "Bərbər", "Barbershop", List.of(
                i("Saç", "Kişi saç kəsimi", 45, "20"),
                i("Saç", "Uşaq saç kəsimi", 30, "12"),
                i("Saç", "Saç + saqqal", 60, "30"),
                i("Saqqal", "Saqqal düzəltmə", 30, "12"),
                i("Saqqal", "Ülgüclə qırxım", 30, "15"),
                i("Saqqal", "Üz qayğısı", 30, "15"))));
        add(new Pack("gozellik", "Gözəllik salonu", "Hair salon", List.of(
                i("Saç", "Qadın saç kəsimi", 60, "30"),
                i("Saç", "Fön və ukladka", 45, "25"),
                from("Saç", "Saç boyama", 120, "80"),
                from("Saç", "Keratin düzləşdirmə", 150, "120"),
                i("Gözəllik", "Manikür", 60, "25"),
                i("Gözəllik", "Pedikür", 75, "35"),
                i("Gözəllik", "Qaş formalaşdırma", 30, "15"))));
        add(new Pack("dirnaq", "Dırnaq", "Nail salon", List.of(
                i("Manikür", "Klassik manikür", 45, "20"),
                i("Manikür", "Gel-lak ilə manikür", 75, "30"),
                i("Pedikür", "Pedikür", 75, "35"),
                i("Pedikür", "Gel-lak ilə pedikür", 90, "45"),
                from("Dırnaq uzatma", "Dırnaq uzatma", 120, "60"),
                i("Dırnaq uzatma", "Gel-lakın çıxarılması", 30, "10"),
                from("Dırnaq uzatma", "Dırnaq dizaynı", 30, "10"))));
        add(new Pack("kirpik", "Kirpik", "Brows & lashes", List.of(
                i("Kirpik", "Kirpik uzatma (klassik)", 120, "70"),
                i("Kirpik", "Kirpik uzatma (həcmli)", 150, "90"),
                i("Kirpik", "Kirpik laminasiyası", 60, "45"),
                i("Kirpik", "Kirpik korreksiyası", 90, "45"),
                i("Qaş", "Qaş formalaşdırma", 30, "15"),
                i("Qaş", "Qaş laminasiyası", 60, "40"),
                i("Qaş", "Qaş boyama", 30, "12"))));
        add(new Pack("spa", "Spa", "Spa & wellness", List.of(
                i("Masaj", "Klassik masaj", 60, "60"),
                i("Masaj", "Rahatlaşdırıcı masaj", 90, "85"),
                i("Masaj", "Anti-selülit masaj", 60, "65"),
                i("Spa", "Üz təmizləmə", 60, "55"),
                i("Spa", "Bədən pilinqi", 45, "50"),
                from("Spa", "Spa proqramı", 120, "140"),
                i("Spa", "Aromaterapiya", 45, "45"))));
    }

    private static void add(Pack p) {
        ALL.put(p.key(), p);
    }

    private ServicePacks() {}
}
