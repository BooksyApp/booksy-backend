package com.booksy.business.api;

import com.booksy.business.service.PublicStudioService;

/**
 * "A salon a customer may see" as one SQL predicate (alias {@code b} on {@code businesses}), the same one the
 * public directory, the search suggestions and the sitemap are built on. Other modules count with it instead of
 * writing their own copy.
 */
public final class ListedSalons {

    /** WHERE-clause text for {@code FROM businesses b}. */
    public static final String PREDICATE = PublicStudioService.LISTED_SALON;

    private ListedSalons() {}
}
