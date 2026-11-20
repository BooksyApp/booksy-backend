package com.booksy.payment.wallet;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * booqi-admin's side of the wallet: payables per salon, manual payout batches, and the only way a
 * balance can be edited by hand (an ADJUSTMENT with a reason, written to the audit log). Works
 * whether or not the flag is on, so an admin can inspect and settle after switching it off.
 */
@RestController
@RequestMapping("/api/admin/wallet")
@PreAuthorize("hasRole('ADMIN')")
public class WalletAdminController {

    public record PayBody(String reference) {}

    /** {@code percent} null clears the salon's override (back to the platform rate). */
    public record CommissionBody(BigDecimal percent) {}

    public record AdjustBody(String email, BigDecimal amount, String reason) {}

    private final JdbcTemplate jdbc;
    private final WalletFlag flag;
    private final WalletLedger ledger;
    private final SettlementService settlement;

    public WalletAdminController(JdbcTemplate jdbc, WalletFlag flag, WalletLedger ledger, SettlementService settlement) {
        this.jdbc = jdbc;
        this.flag = flag;
        this.ledger = ledger;
        this.settlement = settlement;
    }

    private long business(String ref) {
        List<Long> ids = jdbc.queryForList("SELECT id FROM businesses WHERE public_id::text = ?", Long.class, ref);
        if (ids.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such salon");
        return ids.get(0);
    }

    @GetMapping("/summary")
    public Map<String, Object> summary() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("enabled", flag.enabled());
        out.put("commissionPercent", flag.commissionPercent());
        out.put("platformCommissionPercent", flag.commissionPercent());
        out.put("walletCount", jdbc.queryForObject("SELECT COUNT(*) FROM booqi_wallets", Long.class));
        out.put("customerBalances", jdbc.queryForObject("SELECT COALESCE(SUM(balance), 0) FROM booqi_wallets", BigDecimal.class));
        out.put("pendingPayables", jdbc.queryForObject("SELECT COALESCE(SUM(net_amount), 0) FROM settlement_items "
                + "WHERE status = 'PENDING'", BigDecimal.class));
        return out;
    }

    /** Every salon with its own commission override (if any) and the rate that applies today. */
    @GetMapping("/commission/salons")
    public List<Map<String, Object>> commissionSalons(@RequestParam(defaultValue = "") String q) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT public_id::text AS business_ref, name AS business_name, "
                + "commission_percent_override AS override_percent FROM businesses "
                + "WHERE ? = '' OR lower(name) LIKE lower(?) ORDER BY name LIMIT 300", q, "%" + q.trim() + "%");
        BigDecimal platform = flag.commissionPercent();
        for (Map<String, Object> r : rows) {
            r.put("effective_percent", r.get("override_percent") != null ? r.get("override_percent") : platform);
        }
        return rows;
    }

    @PutMapping("/commission/salons/{businessRef}")
    @Transactional
    public Map<String, Object> setSalonCommission(Authentication auth, @PathVariable String businessRef, @RequestBody CommissionBody body) {
        long id = business(businessRef);
        BigDecimal p = body == null ? null : body.percent();
        if (p != null && (p.signum() < 0 || p.compareTo(new BigDecimal("100")) > 0)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Commission must be between 0 and 100");
        }
        jdbc.update("UPDATE businesses SET commission_percent_override = ? WHERE id = ?",
                p == null ? null : p.setScale(2, RoundingMode.HALF_UP), id);
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, 'commission.override', 'business', ?, ?)", auth.getName(), String.valueOf(id),
                    p == null ? "cleared" : p.toPlainString() + "%");
        } catch (Exception ignored) {
            // an audit write must never fail the change it records
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("override_percent", p);
        out.put("effective_percent", settlement.percentFor(id));
        return out;
    }

    /** booqi's own revenue: commissions kept, by month and by salon (default: this year to date). */
    @GetMapping("/commission/revenue")
    public Map<String, Object> commissionRevenue(@RequestParam(required = false) String from, @RequestParam(required = false) String to) {
        java.time.LocalDate end = to == null || to.isBlank() ? java.time.LocalDate.now() : java.time.LocalDate.parse(to);
        java.time.LocalDate start = from == null || from.isBlank() ? end.withDayOfYear(1) : java.time.LocalDate.parse(from);
        return settlement.commissionRevenue(start, end);
    }

    @GetMapping("/payables")
    public List<Map<String, Object>> payables() {
        return settlement.payablesBySalon();
    }

    @GetMapping("/payables/{businessRef}/items")
    public List<Map<String, Object>> items(@PathVariable String businessRef) {
        return settlement.itemsFor(business(businessRef));
    }

    @PostMapping("/payables/{businessRef}/pay")
    public Map<String, Object> pay(Authentication auth, @PathVariable String businessRef, @RequestBody(required = false) PayBody body) {
        return settlement.markBatchPaid(auth.getName(), business(businessRef), body == null ? null : body.reference());
    }

    @GetMapping("/wallets")
    public List<Map<String, Object>> wallets(@RequestParam(defaultValue = "") String q) {
        return jdbc.queryForList("SELECT w.public_id::text AS wallet_ref, u.email, "
                + "TRIM(COALESCE(u.first_name,'') || ' ' || COALESCE(u.last_name,'')) AS name, w.balance, w.updated_at "
                + "FROM booqi_wallets w JOIN users u ON u.id = w.user_id "
                + "WHERE ? = '' OR lower(u.email) LIKE lower(?) ORDER BY w.updated_at DESC LIMIT 100", q, "%" + q.trim() + "%");
    }

    @GetMapping("/wallets/{walletRef}/transactions")
    public List<Map<String, Object>> transactions(@PathVariable String walletRef) {
        return jdbc.queryForList("SELECT t.id, t.type, t.amount, t.balance_after, t.reason, t.actor, t.reference, "
                + "t.created_at, b.name AS business_name FROM wallet_transactions t "
                + "JOIN booqi_wallets w ON w.id = t.wallet_id LEFT JOIN businesses b ON b.id = t.business_id "
                + "WHERE w.public_id::text = ? ORDER BY t.id DESC LIMIT 200", walletRef);
    }

    /** The one way an operator changes a balance: signed amount, mandatory reason, audit row. */
    @PostMapping("/adjust")
    @Transactional
    public Map<String, Object> adjust(Authentication auth, @RequestBody AdjustBody body) {
        String reason = body.reason() == null ? "" : body.reason().trim();
        if (reason.length() < 3) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A reason is required");
        if (reason.length() > 255) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Reason is too long");
        if (body.amount() == null || body.amount().signum() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount must not be zero");
        }
        List<Long> users = jdbc.queryForList("SELECT id FROM users WHERE lower(email) = lower(?)", Long.class,
                body.email() == null ? "" : body.email().trim());
        if (users.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such customer");
        long wallet = ledger.walletOf(users.get(0));
        BigDecimal amount = body.amount().setScale(2, RoundingMode.HALF_UP);
        WalletLedger.Applied a = ledger.apply(wallet, "ADJUSTMENT", amount, "adj:" + java.util.UUID.randomUUID(),
                null, null, "admin", reason, auth.getName());
        jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                + "VALUES (?, 'wallet.adjust', 'wallet', ?, ?)", auth.getName(), String.valueOf(wallet),
                amount + " AZN for " + body.email().trim() + ": " + reason);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("txnId", a.txnId());
        out.put("balance", a.balanceAfter());
        return out;
    }
}
