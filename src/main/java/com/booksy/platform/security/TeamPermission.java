package com.booksy.platform.security;

/**
 * What a salon role can allow. The server enforces these on every request
 * ({@link TeamPermissions}); the manager app lists them on the Roles page and hides
 * pages a role does not include. The Owner role has all of them and a few things no
 * role can be given: managing roles, deleting the salon, billing and paid promotion.
 */
public enum TeamPermission {
    CALENDAR_ALL("Calendar", "See everyone's calendar", "Without it, a team member sees only their own appointments."),
    BOOKINGS_ALL("Calendar", "Change anyone's appointments", "Book, move, cancel and mark no-shows for other team members too."),
    BOOKING_OVERRIDE("Calendar", "Book despite conflicts", "Save a booking even when the salon is closed, the team member is off or the time is already taken, after confirming."),
    TILL("Sales", "Take payments at the till", "Ring up visits, sell products and gift cards, use the cash drawer."),
    REFUNDS("Sales", "Refund payments", "Give money back for a completed sale."),
    SALES_VIEW("Sales", "See sales history", "Past sales, receipts and invoices."),
    ANALYTICS("Sales", "See reports", "Revenue, bookings and client trends."),
    MONEY("Sales", "Manage money", "Tips, commissions, payroll, invoices, tax and cash drawer history."),
    CLIENTS_VIEW("Clients", "See clients", "The client list, contact details and visit history."),
    CLIENTS_MANAGE("Clients", "Add and edit clients", "Create clients and change their details."),
    MARKETING("Clients", "Run marketing", "Campaigns, promo codes, offers, loyalty cards and referrals."),
    REVIEWS("Clients", "Reply to reviews", "Write the salon's public replies."),
    CATALOG("Catalogue", "Manage services and products", "Services, categories, add-ons, products, packages and memberships."),
    TEAM("Team", "Manage the team", "Add and edit team members, their hours and time off, and send invitations."),
    SETTINGS("Business", "Change salon settings", "Business profile, opening hours, booking rules and notifications.");

    private final String group;
    private final String label;
    private final String description;

    TeamPermission(String group, String label, String description) {
        this.group = group;
        this.label = label;
        this.description = description;
    }

    public String group() { return group; }
    public String label() { return label; }
    public String description() { return description; }

    public static boolean isKnown(String key) {
        for (TeamPermission p : values()) if (p.name().equals(key)) return true;
        return false;
    }
}
