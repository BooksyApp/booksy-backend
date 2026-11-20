package com.booksy.payment.money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.money.TaxService;

/**
 * A numbered invoice.
 *
 * <p>Named apart from {@code booking.service.InvoiceService}, which renders a receipt for
 * a sale on the fly. This one issues a document: a number off a gapless sequence, and a
 * snapshot that does not move when the salon's details do.
 *
 * <p>The app could share a receipt — a line of text with a total on it. A customer
 * expensing a haircut needs a document with a number, the salon's tax number, and the
 * tax shown separately, and the numbering has to be gapless per salon per year or the
 * tax office does not accept it.
 *
 * <p>Everything on the invoice is a snapshot taken at issue time. A salon that moves
 * next month must not change the address on an invoice issued today, so nothing here
 * joins back to {@code businesses} at read time.
 */
@Service
public class IssuedInvoiceService {

    private final JdbcTemplate jdbc;
    private final TaxService tax;
    private final ObjectMapper json = new ObjectMapper();

    public IssuedInvoiceService(JdbcTemplate jdbc, TaxService tax) {
        this.jdbc = jdbc;
        this.tax = tax;
    }

    /**
     * Issue an invoice for a completed sale. Idempotent: a sale that already has a live
     * invoice returns it rather than burning a second number, because a number issued and
     * then abandoned is exactly the gap the sequence exists to prevent.
     */
    @Transactional
    public Map<String, Object> issueForSale(long businessId, long saleId, BuyerDetails buyer) {
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT * FROM invoices WHERE sale_id = ? AND status = 'ISSUED' ORDER BY id DESC LIMIT 1", saleId);
        if (!existing.isEmpty()) {
            return publicBooking(existing.get(0));
        }

        Map<String, Object> sale;
        try {
            sale = jdbc.queryForMap(
                    "SELECT id, business_id, appointment_id, client_name, client_email, "
                    + "subtotal, discount_amount, tip_amount, total, tax_amount, tax_rate, sale_date "
                    + "FROM sales WHERE id = ? AND business_id = ?", saleId, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale not found: " + saleId);
        }

        List<Map<String, Object>> items = jdbc.queryForList(
                "SELECT service_name, quantity, unit_price, total_price, tax_rate, tax_amount "
                + "FROM sale_items WHERE sale_id = ? ORDER BY id", saleId);

        Map<String, Object> business = jdbc.queryForMap(
                "SELECT name, legal_name, legal_address, address, tax_number, currency FROM businesses WHERE id = ?",
                businessId);

        // A sale rung up before VAT existed carries zero tax. Recompute from the salon's
        // current settings in that case only — never overwrite a rate that was recorded.
        BigDecimal gross = decimal(sale.get("total"));
        BigDecimal taxAmount = decimal(sale.get("tax_amount"));
        BigDecimal rate = decimal(sale.get("tax_rate"));
        if (taxAmount.signum() == 0 && rate.signum() == 0) {
            TaxService.TaxSplit split = tax.splitFor(businessId, gross);
            taxAmount = split.tax();
            rate = split.ratePercent();
        }
        BigDecimal net = gross.subtract(taxAmount);

        LocalDate issuedOn = LocalDate.now();
        String number = nextNumber(businessId, issuedOn.getYear());

        List<Map<String, Object>> lines = new ArrayList<>();
        for (Map<String, Object> item : items) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("description", item.get("service_name"));
            line.put("quantity", item.get("quantity"));
            line.put("unitPrice", item.get("unit_price"));
            line.put("total", item.get("total_price"));
            line.put("taxRate", item.get("tax_rate") != null ? item.get("tax_rate") : rate);
            line.put("taxAmount", item.get("tax_amount"));
            lines.add(line);
        }
        // A tip is not a taxable supply. It goes on the document because the customer paid
        // it, on its own line so it never lands in the tax base.
        BigDecimal tip = decimal(sale.get("tip_amount"));
        if (tip.signum() > 0) {
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("description", "Tip");
            line.put("quantity", 1);
            line.put("unitPrice", tip);
            line.put("total", tip);
            line.put("taxRate", BigDecimal.ZERO);
            line.put("taxAmount", BigDecimal.ZERO);
            lines.add(line);
        }

        String seller = string(business.get("legal_name")) != null
                ? string(business.get("legal_name")) : string(business.get("name"));
        String sellerAddress = string(business.get("legal_address")) != null
                ? string(business.get("legal_address")) : string(business.get("address"));

        jdbc.update(
                "INSERT INTO invoices (business_id, sale_id, booking_id, number, issued_on, "
                + "seller_name, seller_address, seller_tax_no, buyer_name, buyer_address, buyer_tax_no, buyer_email, "
                + "currency, net_amount, tax_amount, gross_amount, tax_rate, lines) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                businessId, saleId, sale.get("appointment_id"), number, issuedOn,
                seller, sellerAddress, string(business.get("tax_number")),
                buyerName(buyer, sale), buyer != null ? buyer.address() : null,
                buyer != null ? buyer.taxNumber() : null, buyerEmail(buyer, sale),
                string(business.get("currency")), net, taxAmount, gross, rate, writeLines(lines));

        return publicBooking(jdbc.queryForMap("SELECT * FROM invoices WHERE business_id = ? AND number = ?", businessId, number));
    }

    /** The numeric booking_id never leaves the API: swap it for the booking's public UUID. */
    private Map<String, Object> publicBooking(Map<String, Object> row) {
        Map<String, Object> out = new java.util.LinkedHashMap<>(row);
        // The salon's receipt footer and brand colour (Branding), for whatever prints the document.
        if (out.get("business_id") instanceof Number bid) {
            try {
                Map<String, Object> brand = jdbc.queryForMap(
                        "SELECT receipt_footer, brand_color FROM businesses WHERE id = ?", bid.longValue());
                out.put("receipt_footer", brand.get("receipt_footer"));
                // UI2-HUBB-076: the print shows the salon's address and VÖEN; empty (not absent) when unset.
                Map<String, Object> legal = jdbc.queryForMap(
                        "SELECT COALESCE(NULLIF(TRIM(legal_address), ''), NULLIF(TRIM(address), ''), '') AS a, "
                        + "COALESCE(tax_number, '') AS t FROM businesses WHERE id = ?", bid.longValue());
                out.put("salon_address", legal.get("a"));
                out.put("salon_voen", legal.get("t"));
                out.put("brand_color", brand.get("brand_color"));
            } catch (Exception ignored) {
                // Branding is decoration: an invoice without it is still a valid invoice.
            }
        }
        if (out.get("booking_id") instanceof Number n) {
            List<java.util.UUID> ids = jdbc.queryForList(
                    "SELECT public_id FROM appointments WHERE id = ?", java.util.UUID.class, n.longValue());
            out.put("booking_id", ids.isEmpty() ? null : ids.get(0));
        }
        return out;
    }

    public List<Map<String, Object>> list(long businessId, String from, String to) {
        return jdbc.queryForList(
                "SELECT id, number, issued_on, buyer_name, currency, net_amount, tax_amount, gross_amount, status "
                + "FROM invoices WHERE business_id = ? "
                + "AND (?::date IS NULL OR issued_on >= ?::date) "
                + "AND (?::date IS NULL OR issued_on <= ?::date) "
                + "ORDER BY issued_on DESC, id DESC LIMIT 500",
                businessId, from, from, to, to);
    }

    public Map<String, Object> get(long businessId, long invoiceId) {
        try {
            return publicBooking(jdbc.queryForMap("SELECT * FROM invoices WHERE id = ? AND business_id = ?", invoiceId, businessId));
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invoice not found: " + invoiceId);
        }
    }

    /**
     * An invoice is never deleted and never edited — a correction is a void plus a new
     * one, which is what keeps the sequence meaning something.
     */
    @Transactional
    public Map<String, Object> voidInvoice(long businessId, long invoiceId, String reason) {
        int rows = jdbc.update(
                "UPDATE invoices SET status = 'VOID', voided_reason = ? WHERE id = ? AND business_id = ? AND status = 'ISSUED'",
                reason, invoiceId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Invoice is missing or already void");
        }
        return get(businessId, invoiceId);
    }

    /**
     * The next number in this salon's sequence for this year, e.g. {@code 2026/0007}.
     *
     * <p>One statement, so two tills ringing up at the same moment cannot both read 6 and
     * both write 7. The row lock is the sequence's whole reason for existing — a Postgres
     * SEQUENCE would be faster and would leave gaps, which an invoice sequence may not.
     */
    private String nextNumber(long businessId, int year) {
        Integer next = jdbc.queryForObject(
                "INSERT INTO invoice_sequences (business_id, year, last_number) VALUES (?, ?, 1) "
                + "ON CONFLICT (business_id, year) DO UPDATE SET last_number = invoice_sequences.last_number + 1 "
                + "RETURNING last_number",
                Integer.class, businessId, year);
        return year + "/" + String.format("%04d", next != null ? next : 1);
    }

    private String writeLines(List<Map<String, Object>> lines) {
        try {
            return json.writeValueAsString(lines);
        } catch (Exception e) {
            // The totals are the legally required part; losing the line breakdown must not
            // stop the invoice being issued.
            return "[]";
        }
    }

    private static String buyerName(BuyerDetails buyer, Map<String, Object> sale) {
        if (buyer != null && buyer.name() != null && !buyer.name().isBlank()) {
            return buyer.name();
        }
        return string(sale.get("client_name"));
    }

    private static String buyerEmail(BuyerDetails buyer, Map<String, Object> sale) {
        if (buyer != null && buyer.email() != null && !buyer.email().isBlank()) {
            return buyer.email();
        }
        return string(sale.get("client_email"));
    }

    private static BigDecimal decimal(Object value) {
        return value instanceof BigDecimal d ? d
                : value instanceof Number n ? BigDecimal.valueOf(n.doubleValue()) : BigDecimal.ZERO;
    }

    private static String string(Object value) {
        return value != null ? String.valueOf(value) : null;
    }

    /** What the customer wants on the document. All optional — a private customer gives none of it. */
    public record BuyerDetails(String name, String address, String taxNumber, String email) {}

    /**
     * HUB-V3 tax page: the tax on the invoices this salon issued in a period, by rate and by month
     * (void invoices left out). Only what the invoices record — no tax rules are applied here.
     */
    public Map<String, Object> taxSummary(long businessId, LocalDate from, LocalDate to) {
        LocalDate end = to != null ? to : LocalDate.now();
        LocalDate start = from != null ? from : end.withDayOfYear(1);
        if (start.isAfter(end)) start = end;
        String where = "FROM invoices WHERE business_id = ? AND issued_on BETWEEN ? AND ? AND status = 'ISSUED' "
                + "AND NOT EXISTS (SELECT 1 FROM renter_sales rs WHERE rs.id = invoices.sale_id) "; // FG-W5-02: a renter's sales are not the salon's tax base
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("period", Map.of("start", start.toString(), "end", end.toString()));
        out.put("totals", jdbc.queryForMap("SELECT COUNT(*) AS count, COALESCE(SUM(net_amount), 0) AS net, "
                + "COALESCE(SUM(tax_amount), 0) AS tax, COALESCE(SUM(gross_amount), 0) AS gross " + where, businessId, start, end));
        out.put("byRate", jdbc.queryForList("SELECT tax_rate AS rate, COUNT(*) AS count, COALESCE(SUM(net_amount), 0) AS net, "
                + "COALESCE(SUM(tax_amount), 0) AS tax, COALESCE(SUM(gross_amount), 0) AS gross " + where
                + "GROUP BY tax_rate ORDER BY tax_rate DESC", businessId, start, end));
        out.put("byMonth", jdbc.queryForList("SELECT to_char(issued_on, 'YYYY-MM') AS month, COUNT(*) AS count, "
                + "COALESCE(SUM(net_amount), 0) AS net, COALESCE(SUM(tax_amount), 0) AS tax, COALESCE(SUM(gross_amount), 0) AS gross "
                + where + "GROUP BY 1 ORDER BY 1", businessId, start, end));
        out.put("voided", jdbc.queryForObject("SELECT COUNT(*) FROM invoices WHERE business_id = ? AND issued_on BETWEEN ? AND ? "
                + "AND status = 'VOID'", Long.class, businessId, start, end));
        return out;
    }
}
