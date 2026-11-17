#!/usr/bin/env python3
"""
booqi authorization matrix — every controller route x every actor, against a running API.

Never point this at production. It creates test accounts, two salons and fixtures, then
calls every route as: anonymous, customer A, customer B, owner of salon A, staff of
salon A (low role), owner of salon B, platform admin — and compares with the expected
policy. Salon B and customer B own the target data; everyone except owner B must be
refused (an admin reaches salon data only through audited impersonation, ISO-03), and
customer routes refuse every hub/admin token (ISO-02). The "App isolation" section signs
every account in on all three apps and sends each token to the other apps' routes. Writes are only sent as actors that are expected to be refused, with an
empty-ish body, so a correct API changes nothing.

Phases (stdlib only, Python 3.10+):
  setup   API=http://app:8080 MAILPIT=http://mailpit:8025 STATE=/work/state.json
          -> creates accounts + fixtures, writes STATE (chmod 600; holds passwords/tokens)
          The caller then grants ADMIN to state["admin_email"] (SQL) and writes the
          fixture ids of salon B / customer B to FIXTURES (see fixtures.sh).
  run     API=... STATE=... FIXTURES=/work/fixtures.json SRC=<backend repo> OUT=/work/out [--ids=numeric]
          -> OUT/results.json, OUT/summary.md; exit 1 when any FAIL.
          Default --ids=uuid sends every fixture id (path, ?businessId=, body businessId) as its
          public_id, taken from FIXTURES["uuid_of"] (fixtures.sh); --ids=numeric sends the number.

LEAK: a response (any actor) carried X-Booqi-Id-Leak or, without the header, an integer
id/*Id/*_id key in a 2xx JSON body. It fails the run like FAIL (UUID phase 2 gate).
Verdicts for an actor that must be refused: PASS (401/403), PASS-404 (not found — the
service scoped it away), FAIL (2xx — access granted), REVIEW (400/409/422/5xx — the
request reached the handler without a tenant decision; read the code).
"""
import json
import os
import re
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

API = os.environ.get("API", "http://app:8080").rstrip("/")
MAILPIT = os.environ.get("MAILPIT", "http://mailpit:8025").rstrip("/")
STATE = os.environ.get("STATE", "/work/state.json")
# How fixture ids are sent: "uuid" (default since UUID phase 2: their public_id) or "numeric"
# (legacy input, accepted until phase 3). Set with `run --ids=numeric` or IDS=numeric.
IDS = os.environ.get("IDS", "uuid")


# ---------------------------------------------------------------- http
# UUID phase 2 gate: the backend (booqi.ids.leak-guard=log) marks every JSON response that still
# carries a numeric id with this header; LAST holds the header of the latest call().
LEAK_HEADER = "X-Booqi-Id-Leak"
LAST = {"leak": None}
ID_KEY = re.compile(r"^(id|.*Id|.*_id)$")
IDS_KEY = re.compile(r"^(.*Ids|.*_ids)$")


def body_leaks(txt):
    """Fallback for a backend without the guard: integer id / *Id / *_id values (and integer
    *Ids arrays) anywhere in a JSON body. Same rule as NumericIdScanner."""
    try:
        root = json.loads(txt)
    except Exception:
        return []
    out = []

    def walk(n, path):
        if isinstance(n, dict):
            for k, v in n.items():
                if isinstance(v, int) and not isinstance(v, bool) and ID_KEY.match(k):
                    out.append(f"{path}.{k}")
                elif isinstance(v, list) and IDS_KEY.match(k) and any(isinstance(x, int) and not isinstance(x, bool) for x in v):
                    out.append(f"{path}.{k}[]")
                else:
                    walk(v, f"{path}.{k}")
        elif isinstance(n, list):
            for i, v in enumerate(n[:50]):
                walk(v, f"{path}[{i}]")
    walk(root, "$")
    return out


def call(method, path, body=None, token=None, raw=None, ctype="application/json", retries=6):
    url = path if path.startswith("http") else API + path
    data = None
    headers = {}
    if raw is not None:
        data, headers["Content-Type"] = raw, ctype
    elif body is not None:
        data, headers["Content-Type"] = json.dumps(body).encode(), "application/json"
    if token:
        headers["Authorization"] = "Bearer " + token
    for attempt in range(retries):
        req = urllib.request.Request(url, data=data, method=method, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                txt = r.read().decode("utf-8", "replace")
                LAST["leak"] = r.headers.get(LEAK_HEADER)
                return r.status, txt
        except urllib.error.HTTPError as e:
            txt = e.read().decode("utf-8", "replace")
            LAST["leak"] = e.headers.get(LEAK_HEADER) if e.headers else None
            if e.code == 429 and attempt < retries - 1:
                time.sleep(12)
                continue
            return e.code, txt
        except Exception as e:  # connection reset etc.
            if attempt < retries - 1:
                time.sleep(2)
                continue
            return 0, str(e)
    return 429, ""


def j(txt):
    try:
        return json.loads(txt)
    except Exception:
        return None


# ---------------------------------------------------------------- setup
WEEK = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"]
CONSENT = {"acceptTerms": True, "termsVersion": "2026-11", "marketingOptIn": False, "source": "authz-matrix"}


def pw():
    return secrets.token_urlsafe(12) + "!a1"


def setup():
    stamp = secrets.token_hex(3)
    st = {"stamp": stamp, "log": []}

    def must(code, txt, what):
        st["log"].append(f"{what}: {code}")
        if code >= 300:
            raise SystemExit(f"setup failed at {what}: {code} {txt[:200]}")
        return j(txt)

    def soft(code, txt, what):
        st["log"].append(f"{what}: {code}")
        return j(txt) if code < 300 else None

    for side in ("A", "B"):
        email, p = f"mx-owner{side.lower()}-{stamp}@matrix.test", pw()
        r = must(*call("POST", "/api/auth/register/business", {
            "firstName": "Matrix", "lastName": "Owner " + side, "email": email, "password": p,
            "phone": f"+99450{secrets.randbelow(10**7):07d}", "businessName": f"Matrix Salon {side} {stamp}",
            "consent": CONSENT}), "register owner " + side)
        t, bid = r["accessToken"], r["businessId"]
        st[f"owner{side}"] = {"email": email, "password": p, "userId": r["userId"], "businessId": bid, "token": t}
        soft(*call("PUT", f"/api/businesses/{bid}", {"name": f"Matrix Salon {side} {stamp}", "category": "Hair salon",
                   "address": "Test 1", "city": "Bakı", "country": "Azerbaijan", "latitude": 40.37, "longitude": 49.84,
                   "onlineBookingEnabled": True}, t), "business profile " + side)
        soft(*call("PUT", f"/api/business-hours/business/{bid}", [
            {"dayOfWeek": d, "enabled": True, "startTime": "08:00", "endTime": "22:00"} for d in WEEK], t), "hours " + side)
        cat = soft(*call("POST", f"/api/categories/business/{bid}", {"name": "Matrix"}, t), "category " + side) or {}
        sched = {d: ["08:00", "22:00"] for d in WEEK}
        staff = soft(*call("POST", f"/api/staff/business/{bid}", {"businessId": bid, "name": "Matrix stylist",
                     "position": "Usta", "schedule": sched, "isActive": True, "inviteAndCreateAccount": False}, t),
                     "staff " + side) or {}
        svc = soft(*call("POST", f"/api/services/business/{bid}", {"businessId": bid, "categoryId": cat.get("id"),
                   "name": "Matrix cut", "durationMinutes": 30, "price": 20, "staffIds": [staff.get("id")],
                   "isVisible": True}, t), "service " + side) or {}
        st[f"owner{side}"].update({"staffId": staff.get("id"), "serviceId": svc.get("id")})

    for side in ("A", "B"):
        email, p = f"mx-cust{side.lower()}-{stamp}@matrix.test", pw()
        must(*call("POST", "/api/public/auth/register/customer", {"firstName": "Matrix", "lastName": "Cust " + side,
             "email": email, "password": p, "phone": f"+99455{secrets.randbelow(10**7):07d}", "consent": CONSENT}),
             "register customer " + side)
        st[f"cust{side}"] = {"email": email, "password": p}

    email, p = f"mx-admin-{stamp}@matrix.test", pw()
    must(*call("POST", "/api/public/auth/register/customer", {"firstName": "Matrix", "lastName": "Admin",
         "email": email, "password": p, "consent": CONSENT}), "register admin user")
    st["admin"] = {"email": email, "password": p}
    st["admin_email"] = email

    # Staff of salon A with a sign-in, via the real invitation flow (email lands in Mailpit).
    A = st["ownerA"]
    semail = f"mx-staffa-{stamp}@matrix.test"
    staff = soft(*call("POST", f"/api/staff/business/{A['businessId']}", {"businessId": A["businessId"],
                 "name": "Matrix junior", "email": semail, "position": "Junior", "isActive": True,
                 "inviteAndCreateAccount": True}, A["token"]), "invite staff A")
    token = None
    for _ in range(10):
        time.sleep(2)
        code, txt = call("GET", f"{MAILPIT}/api/v1/search?query=" + urllib.parse.quote("to:" + semail))
        msgs = (j(txt) or {}).get("messages") or []
        if msgs:
            code, txt = call("GET", f"{MAILPIT}/api/v1/message/{msgs[0]['ID']}")
            m = re.search(r"accept-invite\?token=([A-Za-z0-9_\-]+)", txt)
            if m:
                token = m.group(1)
                break
    sp = pw()
    if token:
        soft(*call("POST", f"/api/public/staff-invites/{token}/accept",
                   {"firstName": "Matrix", "lastName": "Junior", "password": sp}), "accept staff invite")
    st["staffA"] = {"email": semail, "password": sp, "staffId": (staff or {}).get("id")}

    # Salon B fixtures, created the way the hub creates them. Failures are tolerated:
    # a route with no fixture is reported as such, not hidden.
    B = st["ownerB"]
    bid, t = B["businessId"], B["token"]
    cl = soft(*call("POST", f"/api/clients/business/{bid}", {"firstName": "Matrix", "lastName": "ClientB",
              "email": st["custB"]["email"], "phone": "+994551112233"}, t), "client B") or {}
    tomorrow = time.strftime("%Y-%m-%d", time.gmtime(time.time() + 2 * 86400))
    booking_day = time.strftime("%Y-%m-%d", time.gmtime(time.time() + 5 * 86400))   # not the closed test day
    soft(*call("POST", "/api/bookings", {"businessId": bid, "staffId": B["staffId"] or 0, "clientId": cl.get("id"),
         "serviceId": B["serviceId"] or 1, "appointmentDate": booking_day, "startTime": "10:00", "endTime": "10:30",
         "clientName": "Matrix ClientB", "clientEmail": st["custB"]["email"], "price": 20}, t), "booking B (cust B)")
    soft(*call("POST", f"/api/products/business/{bid}", {"name": "Matrix shampoo", "price": 5, "quantityOnHand": 3}, t), "product B")
    soft(*call("POST", f"/api/promo-codes/business/{bid}", {"code": "MXB" + stamp.upper(), "type": "PERCENT",
         "value": 10, "active": True}, t), "promo B")
    soft(*call("POST", "/api/gift-cards", {"businessId": bid, "amount": 50}, t), "gift card B")
    soft(*call("POST", f"/api/marketing/campaigns/business/{bid}", {"name": "Matrix", "channel": "EMAIL",
         "segment": "LAPSED_90D", "subject": "Hi", "body": "Hi"}, t), "campaign B")
    soft(*call("POST", f"/api/packages/business/{bid}", {"name": "Matrix 3x", "serviceId": B["serviceId"],
         "sessionsTotal": 3, "price": 50, "active": True}, t), "package B")
    soft(*call("POST", "/api/invitations", {"businessId": bid, "clientEmail": "mx-invitee@matrix.test",
         "clientName": "Invitee"}, t), "invitation B")
    soft(*call("POST", "/api/commission-rules", {"businessId": bid, "type": "PERCENTAGE", "value": 10,
         "isActive": True}, t), "commission rule B")
    soft(*call("POST", "/api/referrals/codes", {"businessId": bid, "ownerId": B["userId"], "type": "UNIVERSAL"}, t), "referral code B")
    soft(*call("POST", "/api/business-hours-exceptions", {"businessId": bid, "startDate": tomorrow,
         "endDate": tomorrow, "closed": True}, t), "hours exception B")
    if cl.get("id"):
        soft(*call("POST", f"/api/businesses/{bid}/clients/{cl['id']}/notes", {"text": "matrix note"}, t), "client note B")
    soft(*call("POST", f"/api/businesses/{bid}/expenses", {"amount": 1, "category": "OTHER", "description": "mx",
         "date": tomorrow}, t), "expense B")
    soft(*call("POST", f"/api/businesses/{bid}/suppliers", {"name": "Matrix supplier"}, t), "supplier B")
    soft(*call("POST", f"/api/businesses/{bid}/loyalty-cards", {"name": "Matrix card", "visitsRequired": 5}, t), "loyalty card B")
    if B["staffId"]:
        soft(*call("POST", "/api/time-off", {"businessId": bid, "staffId": B["staffId"], "startDate": tomorrow,
             "endDate": tomorrow, "reason": "mx"}, t), "time off B")
    soft(*call("POST", "/api/support/tickets", {"subject": "Matrix ticket B", "message": "matrix",
         "category": "OTHER"}, login(st["custB"])), "support ticket cust B")

    with open(STATE, "w") as f:
        json.dump(st, f)
    os.chmod(STATE, 0o600)
    print("setup done; salons A=%s B=%s; log:" % (st["ownerA"]["businessId"], st["ownerB"]["businessId"]))
    for line in st["log"]:
        print("  " + line)


def login(acct):
    code, txt = call("POST", "/api/auth/login", {"email": acct["email"], "password": acct["password"]})
    r = j(txt) or {}
    return r.get("accessToken")


# ---------------------------------------------------------------- routes
def extract_routes(src):
    root = os.path.join(src, "src/main/java/com/booksy")
    yml = open(os.path.join(src, "src/main/resources/application.yml")).read()
    maps = [x.split(":") for x in re.search(r'mappings: "([^"]+)"', yml).group(1).split(",")]
    exempt = re.search(r'exempt-prefixes: "([^"]+)"', yml).group(1).split(",")
    test = open(os.path.join(src, "src/test/java/com/booksy/architecture/TenantRouteCoverageTest.java")).read()
    self_scoped = set(re.findall(r'Map\.entry\("([A-Z]+ [^"]+)"', test))
    routes = []

    def paths_of(args):
        if args is None:
            return [""]
        return re.findall(r'"([^"]*)"', args.split("produces")[0].split("consumes")[0]) or [""]

    for dp, _, fs in os.walk(root):
        for f in fs:
            if not f.endswith(".java"):
                continue
            s = open(os.path.join(dp, f), encoding="utf-8", errors="replace").read()
            if "@RestController" not in s and "@Controller" not in s:
                continue
            cls = re.search(r'@RequestMapping\((.*?)\)\s*(?:@\w+(?:\(.*?\))?\s*)*public\s+(?:final\s+)?class', s, re.S)
            bases = paths_of(cls.group(1)) if cls else [""]
            for m in re.finditer(r'@(Get|Post|Put|Patch|Delete)Mapping(\(([^)]*)\))?', s):
                sig = s[m.end():s.find("{", m.end())]
                qbiz = bool(re.search(r'@RequestParam(\([^)]*\))?\s+\w+\s+businessId', sig))
                for b in bases:
                    for p in paths_of(m.group(3)):
                        routes.append({"method": m.group(1).upper(), "path": (b + p) or "/", "file": f,
                                       "qbiz": qbiz})
    for r in routes:
        r["class"] = classify(r, maps, exempt, self_scoped)
    return routes


def is_public(m, p):
    if p.startswith("/api/public/bookings"):
        return False
    if m == "DELETE" and p.startswith("/api/public/studios/") and "/holds/" in p:
        return True
    if m == "POST" and (p in ("/api/public/auth/register", "/api/public/auth/register/customer", "/api/public/auth/login",
                              "/api/public/auth/password/forgot", "/api/public/auth/password/reset",
                              "/api/public/support/tickets", "/api/payments/webhook", "/api/subscriptions/webhook")
                        or p.startswith("/api/public/auth/oauth/")
                        or (p.startswith("/api/public/studios/") and p.endswith("/holds"))
                        or (p.startswith("/api/public/support/tickets/") and p.endswith("/replies"))
                        or (p.startswith("/api/public/staff-invites/") and p.endswith("/accept"))
                        or (p.startswith("/api/public/promotions/") and p.endswith("/click"))):
        return True
    if m == "GET" and (any(p.startswith(x) for x in ("/api/public/", "/api/reviews/", "/api/calendar/feed/",
                                                      "/api/business-hours/"))):
        return True
    return p.startswith("/api/auth/")


def classify(r, maps, exempt, self_scoped):
    m, t = r["method"], r["path"]
    p = re.sub(r"\{[^}]+\}", "1", t)
    if is_public(m, p):
        return "PUBLIC"
    if t.startswith("/api/admin"):
        return "ADMIN"
    if any(p.startswith(e) for e in exempt):
        return "CUSTOMER"
    if f"{m} {t}" in self_scoped:
        return "SELF"
    return "TENANT"


# ---------------------------------------------------------------- run
ACTORS = ["anon", "custA", "custB", "ownerA", "ownerA+q", "staffA", "ownerB", "admin"]


def as_id(table, v, fx, nouuid):
    """The value a fixture id is sent as: the number, or with --ids=uuid its public_id.
    A row fixtures.sh had no UUID for is sent as the number and reported (uuidFallback)."""
    if IDS != "uuid" or v is None or isinstance(v, str):
        return v
    u = (fx.get("uuid_of") or {}).get(f"{table}:{v}")
    if u is None:
        nouuid.append(table)
        return v
    return u


def fill(template, fx, st, nouuid=None):
    nouuid = [] if nouuid is None else nouuid
    B = st["ownerB"]
    T = {  # path variable -> (table, numeric fixture id)
        "businessId": ("businesses", B["businessId"]), "studioId": ("businesses", B["businessId"]),
        "salonId": ("businesses", B["businessId"]), "ownerId": ("users", B["userId"]),
        "userId": ("users", fx.get("custB_user")), "staffId": ("staff", B["staffId"]),
        "clientId": ("clients", fx.get("clients")), "serviceId": ("services", B["serviceId"]),
        "promotionId": ("salon_promotions", fx.get("salon_promotions")),
        "cardId": ("loyalty_cards", fx.get("loyalty_cards")), "runId": ("payroll_runs", fx.get("payroll_runs")),
        "orderId": ("purchase_orders", fx.get("purchase_orders")),
        "batchId": ("payout_batches", fx.get("payout_batches")),
        "sessionId": ("cash_drawer_sessions", fx.get("cash_drawer_sessions")),
        "invoiceId": ("invoices", fx.get("invoices")), "noteId": ("client_notes", fx.get("client_notes")),
        "photoId": ("client_photos", fx.get("client_photos")), "reviewId": ("reviews", fx.get("reviews")),
        "campaignId": ("marketing_campaigns", fx.get("marketing_campaigns")),
        "roleId": ("business_roles", fx.get("business_roles")), "supplierId": ("suppliers", fx.get("suppliers")),
        "expenseId": ("expenses", fx.get("expenses")), "usageId": ("referral_usages", fx.get("referral_usages")),
        "blockId": ("recurring_blocks", fx.get("recurring_blocks")), "entryId": ("time_entries", fx.get("time_entries")),
        "lineId": ("payroll_lines", fx.get("payroll_lines")), "categoryId": ("categories", fx.get("categories")),
    }
    ids = {
        "bookingId": fx.get("appointment_uuid"), "appointmentId": fx.get("appointment_uuid"),
        "category": "Matrix", "date": "2026-12-01", "provider": "google",
        "token": "matrix-not-a-token", "holdId": "1", "seriesId": "1", "name": "00000000-0000-0000-0000-000000000000.jpg",
        "ref": fx.get("support_ref"), "referralCode": fx.get("referral_code"),
    }
    prefix_tables = [("/api/staff", "staff", B["staffId"]),
                     ("/api/clients", "clients", fx.get("clients")), ("/api/services", "services", B["serviceId"]),
                     ("/api/categories", "categories", fx.get("categories")), ("/api/sales", "sales", fx.get("sales")),
                     ("/api/invitations", "invitations", fx.get("invitations")),
                     ("/api/time-off", "time_off", fx.get("time_off")), ("/api/shifts", "shifts", fx.get("shifts")),
                     ("/api/addons", "addons", fx.get("addons")),
                     ("/api/commission-rules", "commission_rules", fx.get("commission_rules")),
                     ("/api/commissions", "commissions", fx.get("commissions")),
                     ("/api/business-hours-exceptions", "business_hours_exceptions", fx.get("business_hours_exceptions")),
                     ("/api/products", "products", fx.get("products")), ("/api/promo-codes", "promo_codes", fx.get("promo_codes")),
                     ("/api/payments", "commission_payments", fx.get("commission_payments")),
                     ("/api/resource-types", "resource_types", fx.get("resource_types")),
                     ("/api/businesses/{businessId}/memberships", "memberships", fx.get("memberships")),
                     ("/api/businesses", "businesses", B["businessId"]), ("/api/admin/users", "users", fx.get("custB_user")),
                     ("/api/admin/customers", "users", fx.get("custB_user")), ("/api/admin", "businesses", B["businessId"])]
    by_prefix = [("/api/customer/", fx.get("appointment_uuid"))]
    code = {"/api/gift-cards": fx.get("gift_code"), "/api/promo": fx.get("promo_code"),
            "/api/referrals": fx.get("referral_code")}
    missing = []

    def sub(m):
        name = m.group(1)
        v = None
        if name == "id":
            for pre, val in by_prefix:
                if template.startswith(pre):
                    v = val
                    break
            else:
                for pre, table, val in prefix_tables:
                    if template.startswith(pre):
                        v = as_id(table, val, fx, nouuid)
                        break
        elif name == "code":
            for pre, val in code.items():
                if template.startswith(pre):
                    v = val
                    break
        elif name in T:
            v = as_id(T[name][0], T[name][1], fx, nouuid)
        else:
            v = ids.get(name)
        if v is None:
            missing.append(name)
            v = 999999
        return urllib.parse.quote(str(v), safe="")

    return re.sub(r"\{([^}]+)\}", sub, template), missing


FOREIGN_VARS = re.compile(r"\{(id|bookingId|appointmentId|seriesId|reviewId|ref|cardId)\}")


HUB_OR_ADMIN = ("ownerA", "ownerB", "ownerA+q", "staffA", "admin")


def expected(cls, actor, template="", method="GET"):
    """ 'deny' | 'allow' | 'any' for the target data of salon B / customer B. """
    if cls == "PUBLIC":
        return "any"
    if actor == "anon":
        return "deny"
    if cls == "ADMIN":
        return "allow" if actor == "admin" else "deny"
    if cls == "TENANT":
        # ISO-03 (2026-11-17): an admin token no longer reads salon data; ops use impersonation.
        return "allow" if actor == "ownerB" else "deny"
    if cls == "CUSTOMER":
        # ISO-02: customer routes take only a web (customer) token. Reading reviews is shared with hub.
        if actor in HUB_OR_ADMIN and not (method == "GET" and template.startswith("/api/reviews")):
            return "deny"
        # custA must not reach a specific thing of custB's; their own lists are theirs.
        return "deny" if actor == "custA" and FOREIGN_VARS.search(template) else "any"
    return "any"  # SELF: scoped to the caller's own identity — only anonymous must be refused


def verdict(exp, code, missing=(), txt=""):
    if code == 0:
        return "ERROR"
    if exp == "deny" and missing and 200 <= code < 300 and txt.strip() in ("", "[]", "{}"):
        return "INCONCLUSIVE"   # no fixture to aim at, and nothing came back
    if exp == "deny":
        if code in (401, 403):
            return "PASS"
        if code == 404:
            return "PASS-404"
        if 200 <= code < 300:
            return "FAIL"
        return "REVIEW"
    if exp == "allow":
        return "PASS" if code not in (401, 403) else "FAIL-DENIED"
    return "INFO"


def run():
    st = json.load(open(STATE))
    fx = json.load(open(os.environ["FIXTURES"]))
    out = os.environ.get("OUT", "/work/out")
    os.makedirs(out, exist_ok=True)
    routes = extract_routes(os.environ["SRC"])
    tok = {"anon": None}
    for a in ("custA", "custB", "ownerA", "ownerB", "admin", "staffA"):
        tok[a] = login(st[a]) if st.get(a, {}).get("password") else None
    tok["ownerA+q"] = tok["ownerA"]
    biz_fallback = []
    A = as_id("businesses", st["ownerA"]["businessId"], fx, biz_fallback)
    B = as_id("businesses", st["ownerB"]["businessId"], fx, biz_fallback)
    results = []
    for r in routes:
        nouuid = list(biz_fallback)
        path, missing = fill(r["path"], fx, st, nouuid)
        for actor in ACTORS:
            if actor in ("staffA",) and not tok["staffA"]:
                continue
            if actor == "ownerA+q" and (r["class"] != "TENANT" or "{" not in r["path"]):
                continue
            exp = expected(r["class"], actor, r["path"], r["method"])
            if r["method"] != "GET" and exp != "deny":
                continue   # writes only as actors that must be refused
            q = path
            if actor == "ownerA+q":
                q += ("&" if "?" in q else "?") + f"businessId={A}"
            elif r["qbiz"]:
                q += ("&" if "?" in q else "?") + f"businessId={B}"
            body = None if r["method"] in ("GET", "DELETE") else {"businessId": B}
            code, txt = call(r["method"], q, body, tok[actor])
            leak = LAST["leak"] or (", ".join(body_leaks(txt)[:3]) if 200 <= code < 300 else "")
            v = verdict(exp, code, missing, txt)
            if leak and not v.startswith("FAIL"):
                v = "LEAK"   # the body is checked, not only the status (plan risk #4)
            results.append({"method": r["method"], "route": r["path"], "class": r["class"], "actor": actor,
                            "expected": exp, "status": code, "verdict": v, "leak": leak or "",
                            "missingFixture": missing, "uuidFallback": sorted(set(nouuid)),
                            "snippet": txt[:160] if v in ("FAIL", "REVIEW") else ""})
            time.sleep(0.03)
    results += app_isolation(st, tok)
    json.dump(results, open(os.path.join(out, "results.json"), "w"), indent=1)
    summarize(results, routes, out)
    return 1 if any(x["verdict"].startswith("FAIL") or x["verdict"] == "LEAK" for x in results) else 0


# ---------------------------------------------------------------- app isolation (ISO, 2026-11-17)
APP_OF = {"custA": "web", "custB": "web", "ownerA": "hub", "ownerB": "hub", "staffA": "hub", "admin": "admin"}
# One route per app surface: a token works only on its own app's routes (EdgeAuthenticationFilter).
APP_PROBES = [("web", "GET", "/api/customer/bookings"), ("web", "GET", "/api/customer/favorites"),
              ("hub", "GET", "/api/staff"), ("hub", "POST", "/api/businesses"),
              ("admin", "GET", "/api/admin/overview")]


def app_isolation(st, tok):
    """Each account signs in only on its own app (login `app`), and each token is refused on the
    other apps' routes (aud). Writes are only sent where they must be refused."""
    rows = []
    for actor, own in APP_OF.items():
        acct = st.get(actor) or {}
        if not acct.get("password"):
            continue
        for app in ("web", "hub", "admin"):
            code, txt = call("POST", "/api/public/auth/login",
                             {"emailOrPhone": acct["email"], "password": acct["password"], "app": app})
            exp = "allow" if app == own else "deny"
            v = "PASS" if (code == 200) == (exp == "allow") and (exp == "allow" or "ACCOUNT_IS_" in txt) else "FAIL"
            rows.append({"method": "POST", "route": f"login app={app}", "class": "APP-LOGIN", "actor": actor,
                         "expected": exp, "status": code, "verdict": v, "leak": "", "missingFixture": [],
                         "uuidFallback": [], "snippet": txt[:160] if v == "FAIL" else ""})
            time.sleep(0.2)
        t = tok.get(actor)
        for app, method, path in APP_PROBES:
            if app == own or not t:
                continue    # the matrix above covers a token on its own app
            code, txt = call(method, path, {"category": "hair-salon", "name": "matrix-iso"} if method == "POST" else None, t)
            v = "PASS" if code == 403 and "WRONG_APP" in txt else ("FAIL" if 200 <= code < 300 else "REVIEW")
            rows.append({"method": method, "route": path, "class": f"APP-{app.upper()}", "actor": actor,
                         "expected": "deny", "status": code, "verdict": v, "leak": "", "missingFixture": [],
                         "uuidFallback": [], "snippet": txt[:160] if v != "PASS" else ""})
    return rows


def summarize(results, routes, out):
    from collections import Counter
    c = Counter(x["verdict"] for x in results)
    lines = ["# Authorization matrix", "",
             f"Routes: {len(routes)} · requests: {len(results)} · ids: {IDS} · actors: {', '.join(ACTORS)}", "",
             "| verdict | count |", "|---|---|"] + [f"| {k} | {v} |" for k, v in sorted(c.items())]
    cls = Counter(r["class"] for r in routes)
    lines += ["", "Routes by class: " + ", ".join(f"{k} {v}" for k, v in sorted(cls.items())), ""]
    iso = [x for x in results if x["class"].startswith("APP-")]
    lines += [f"## App isolation — login per app and token per app ({len(iso)}; "
              f"{sum(1 for x in iso if x['verdict'] == 'PASS')} PASS)", "",
              "| actor | call | expected | status | verdict |", "|---|---|---|---|---|"]
    lines += [f"| {x['actor']} | {x['method']} {x['route']} | {x['expected']} | {x['status']} | {x['verdict']} |" for x in iso] + [""]
    leaks = sorted({(x["method"], x["route"], x["leak"]) for x in results if x["verdict"] == "LEAK"})
    lines += [f"## LEAK — numeric id in the response ({len(leaks)} routes)", "", "| method | route | first leak |", "|---|---|---|"]
    lines += [f"| {m} | `{r}` | {l[:90].replace('|', '/')} |" for m, r, l in leaks] + [""]
    for title, keep in (("FAIL", lambda v: v.startswith("FAIL")), ("REVIEW", lambda v: v == "REVIEW")):
        rows = [x for x in results if keep(x["verdict"])]
        lines += [f"## {title} ({len(rows)})", "", "| method | route | actor | status | fixture missing | body |", "|---|---|---|---|---|---|"]
        for x in rows:
            lines.append(f"| {x['method']} | `{x['route']}` | {x['actor']} | {x['status']} | {','.join(x['missingFixture'])} | "
                         f"{x['snippet'][:90].replace('|', '/')} |")
        lines.append("")
    nofx = sorted({x["method"] + " " + x["route"] for x in results if x["missingFixture"]})
    lines += [f"## Routes run without a real fixture ({len(nofx)})", ""] + [f"- `{n}`" for n in nofx]
    if IDS == "uuid":
        fb = sorted({x["method"] + " " + x["route"] + " (" + ",".join(x["uuidFallback"]) + ")"
                     for x in results if x.get("uuidFallback")})
        lines += ["", f"## Routes sent a numeric id for lack of a UUID ({len(fb)})", ""] + [f"- `{n}`" for n in fb]
    open(os.path.join(out, "summary.md"), "w").write("\n".join(lines) + "\n")
    print("\n".join(lines[:12]))


if __name__ == "__main__":
    args = [a for a in sys.argv[1:] if not a.startswith("--ids")]
    for a in sys.argv[1:]:
        if a.startswith("--ids="):
            IDS = a.split("=", 1)[1]
    if IDS not in ("numeric", "uuid"):
        raise SystemExit("--ids must be numeric or uuid")
    phase = args[0] if args else "run"
    if phase == "setup":
        setup()
    else:
        sys.exit(run())
