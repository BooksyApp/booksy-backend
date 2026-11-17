package com.booksy.staff.api;

/**
 * One portfolio photo. {@code id}, {@code staffId} and {@code serviceId} are internal ids —
 * controllers flip them to public UUIDs on the way out (@IdsOut).
 *
 * @param url       our public upload URL (/api/public/uploads/&lt;uuid&gt;.jpg)
 * @param serviceId the service the work shows, or null
 */
public record PortfolioPhoto(long id, long staffId, String url, String caption, Long serviceId, int position) {}
