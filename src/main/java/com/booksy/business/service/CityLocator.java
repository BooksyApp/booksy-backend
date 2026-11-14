package com.booksy.business.service;

import java.util.List;

/**
 * The city a salon is in, from its coordinates: the nearest major city of the markets booqi
 * serves, within 40 km. Addresses are free text in several orders and languages ("Nizami,
 * Salatın Əsgərova küçəsi, Yasamal rayonu, Bakı, 1009, …") and the geocoder answers with a
 * district for Baku, so neither can be trusted to name the city.
 */
public final class CityLocator {

    private record City(String name, double lat, double lng) {}

    private static final List<City> CITIES = List.of(
            // Poland
            new City("Warszawa", 52.2297, 21.0122), new City("Kraków", 50.0647, 19.9450),
            new City("Łódź", 51.7592, 19.4560), new City("Wrocław", 51.1079, 17.0385),
            new City("Poznań", 52.4064, 16.9252), new City("Gdańsk", 54.3520, 18.6466),
            new City("Gdynia", 54.5189, 18.5305), new City("Szczecin", 53.4285, 14.5528),
            new City("Bydgoszcz", 53.1235, 18.0084), new City("Lublin", 51.2465, 22.5684),
            new City("Katowice", 50.2649, 19.0238), new City("Białystok", 53.1325, 23.1688),
            new City("Częstochowa", 50.8118, 19.1203), new City("Rzeszów", 50.0412, 21.9991),
            new City("Toruń", 53.0138, 18.5984), new City("Kielce", 50.8661, 20.6286),
            new City("Olsztyn", 53.7784, 20.4801), new City("Opole", 50.6751, 17.9213),
            // Azerbaijan
            new City("Bakı", 40.4093, 49.8671), new City("Sumqayıt", 40.5897, 49.6686),
            new City("Gəncə", 40.6828, 46.3606), new City("Mingəçevir", 40.7703, 47.0496),
            new City("Lənkəran", 38.7529, 48.8510), new City("Şəki", 41.1919, 47.1706),
            new City("Şirvan", 39.9378, 48.9290), new City("Naxçıvan", 39.2089, 45.4122),
            new City("Quba", 41.3611, 48.5134), new City("Xaçmaz", 41.4591, 48.8021));

    private static final double MAX_KM = 40;

    private CityLocator() {}

    /** The nearest listed city within 40 km, or null. */
    public static String cityOf(Double lat, Double lng) {
        if (lat == null || lng == null) return null;
        City best = null;
        double bestKm = Double.MAX_VALUE;
        for (City c : CITIES) {
            double km = km(lat, lng, c.lat, c.lng);
            if (km < bestKm) {
                bestKm = km;
                best = c;
            }
        }
        return best != null && bestKm <= MAX_KM ? best.name : null;
    }

    static double km(double lat1, double lng1, double lat2, double lng2) {
        double r = 6371, dLat = Math.toRadians(lat2 - lat1), dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2) + Math.cos(Math.toRadians(lat1))
                * Math.cos(Math.toRadians(lat2)) * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        return 2 * r * Math.asin(Math.sqrt(a));
    }
}
