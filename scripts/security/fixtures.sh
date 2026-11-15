#!/bin/sh
# Prints the fixture ids of salon B / customer B as JSON for authz_matrix.py.
# usage: PSQL="docker compose exec -T postgres psql -U booksy booksy_platform" fixtures.sh <businessIdB> <custBEmail>
B="$1"; CE="$2"
q() { $PSQL -Atc "$1" 2>/dev/null | head -1; }
printf '{'
for t in clients categories sales invitations time_off shifts addons commission_rules commissions \
         business_hours_exceptions products promo_codes commission_payments resource_types promotions \
         loyalty_cards payroll_runs purchase_orders payout_batches cash_drawer_sessions invoices client_notes \
         client_photos reviews marketing_campaigns business_roles suppliers expenses referral_usages rota_blocks \
         timesheet_entries; do
  v=$(q "SELECT min(id) FROM $t WHERE business_id = $B")
  [ -n "$v" ] && printf '"%s":%s,' "$t" "$v"
done
v=$(q "SELECT public_id FROM appointments WHERE business_id = $B ORDER BY id LIMIT 1"); [ -n "$v" ] && printf '"appointment_uuid":"%s",' "$v"
v=$(q "SELECT code FROM gift_cards WHERE business_id = $B LIMIT 1"); [ -n "$v" ] && printf '"gift_code":"%s",' "$v"
v=$(q "SELECT code FROM promo_codes WHERE business_id = $B LIMIT 1"); [ -n "$v" ] && printf '"promo_code":"%s",' "$v"
v=$(q "SELECT code FROM referral_codes WHERE business_id = $B LIMIT 1"); [ -n "$v" ] && printf '"referral_code":"%s",' "$v"
v=$(q "SELECT ref FROM support_tickets WHERE LOWER(email) = LOWER('$CE') LIMIT 1"); [ -n "$v" ] && printf '"support_ref":"%s",' "$v"
v=$(q "SELECT min(id) FROM payroll_lines WHERE run_id IN (SELECT id FROM payroll_runs WHERE business_id = $B)"); [ -n "$v" ] && printf '"payroll_lines":%s,' "$v"
v=$(q "SELECT id FROM users WHERE LOWER(email) = LOWER('$CE')"); printf '"custB_user":%s' "${v:-null}"
printf '}\n'
