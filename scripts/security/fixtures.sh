#!/bin/sh
# Prints the fixture ids of salon B / customer B as JSON for authz_matrix.py.
# usage: PSQL="docker compose exec -T postgres psql -U booksy booksy_platform" fixtures.sh <businessIdB> <custBEmail> [businessIdA]
# (salon ids as number or public UUID)
# Besides the numeric ids it prints "uuid_of": {"<table>:<id>": "<public_id>"} for every fixture row
# whose table has a public_id column, so `authz_matrix.py run --ids=uuid` can address them by UUID.
# Read-only: SELECTs only.
B="$1"; CE="$2"; A="$3"
q() { $PSQL -Atc "$1" 2>/dev/null | head -1; }
qa() { $PSQL -Atc "$1" 2>/dev/null; }
# Since UUID phase 2 the API (and so STATE) hands out public ids: accept either form.
num() { case "$1" in ''|*[!0-9]*) [ -n "$1" ] && q "SELECT id FROM $2 WHERE public_id::text = '$1'" ;; *) echo "$1" ;; esac; }
B=$(num "$B" businesses); A=$(num "$A" businesses)
case "$B" in ''|*[!0-9]*) echo "fixtures.sh: unknown salon B" >&2; exit 1 ;; esac
case "$CE" in *"'"*) echo "fixtures.sh: bad email" >&2; exit 1 ;; esac
UU=""
uu() {  # uu <table> <numeric id>: remember that row's public_id, if the table has one
  [ -n "$2" ] || return 0
  u=$(q "SELECT public_id FROM $1 WHERE id = $2")
  [ -n "$u" ] && UU="$UU\"$1:$2\":\"$u\","
  return 0
}
printf '{'
for t in clients categories sales invitations time_off shifts addons commission_rules commissions \
         business_hours_exceptions products promo_codes commission_payments resource_types salon_promotions \
         loyalty_cards payroll_runs purchase_orders payout_batches cash_drawer_sessions invoices client_notes \
         client_photos reviews marketing_campaigns business_roles suppliers expenses referral_usages recurring_blocks \
         time_entries memberships client_memberships gift_cards; do
  v=$(q "SELECT min(id) FROM $t WHERE business_id = $B")
  [ -n "$v" ] && printf '"%s":%s,' "$t" "$v" && uu "$t" "$v"
done
v=$(q "SELECT public_id FROM appointments WHERE business_id = $B ORDER BY id LIMIT 1"); [ -n "$v" ] && printf '"appointment_uuid":"%s",' "$v"
v=$(q "SELECT code FROM gift_cards WHERE business_id = $B LIMIT 1"); [ -n "$v" ] && printf '"gift_code":"%s",' "$v"
v=$(q "SELECT code FROM promo_codes WHERE business_id = $B LIMIT 1"); [ -n "$v" ] && printf '"promo_code":"%s",' "$v"
v=$(q "SELECT code FROM referral_codes WHERE business_id = $B LIMIT 1"); [ -n "$v" ] && printf '"referral_code":"%s",' "$v"
v=$(q "SELECT ref FROM support_tickets WHERE LOWER(email) = LOWER('$CE') LIMIT 1"); [ -n "$v" ] && printf '"support_ref":"%s",' "$v"
v=$(q "SELECT min(id) FROM payroll_lines WHERE run_id IN (SELECT id FROM payroll_runs WHERE business_id = $B)"); [ -n "$v" ] && printf '"payroll_lines":%s,' "$v" && uu payroll_lines "$v"
# Rows the matrix takes from STATE (salons, owner, staff, service) — mapped to UUIDs here too.
uu businesses "$B"; [ -n "$A" ] && uu businesses "$A"
uu users "$(q "SELECT owner_id FROM businesses WHERE id = $B")"
for r in $(qa "SELECT id FROM staff WHERE business_id = $B"); do uu staff "$r"; done
for r in $(qa "SELECT id FROM services WHERE business_id = $B"); do uu services "$r"; done
v=$(q "SELECT id FROM users WHERE LOWER(email) = LOWER('$CE')"); uu users "$v"
printf '"uuid_of":{%s},' "${UU%,}"
printf '"custB_user":%s' "${v:-null}"
printf '}\n'
