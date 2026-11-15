package com.booksy.platform.geo;

import java.util.Optional;

/** IP literal to ISO 3166-1 alpha-2 country, from a local database. Never calls out. */
public interface CountryLookup {
    Optional<String> countryOf(String ipLiteral);
}
