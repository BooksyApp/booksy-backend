package com.booksy.staff.api;

import java.util.List;

/**
 * FG-W2-29: a specialist's "Works" gallery as public pages show it. Only active staff of the
 * given salon are ever returned — a photo of a deactivated master or of another salon is not.
 */
public interface StaffPortfolioApi {

    /** Every active specialist's photos in one salon, grouped by staff then in their order. */
    List<PortfolioPhoto> publicPortfolio(long businessId);

    /** One specialist's photos; empty when the person is not an active member of that salon. */
    List<PortfolioPhoto> publicPortfolio(long businessId, long staffId);

    /** Whether {@code staffId} is an active team member of {@code businessId}. */
    boolean isActiveStaffOf(long businessId, long staffId);
}
