#!/usr/bin/env python3
"""
booqi business-logic / abuse checks — companion to authz_matrix.py (same STATE/FIXTURES).
Never against production. Mail goes to Mailpit on staging/local only.

  API=http://app:8080 MAILPIT=http://mailpit:8025 STATE=... FIXTURES=... python abuse_checks.py
Prints one line per check: PASS / FAIL / INFO with the observed behaviour.
"""
import base64
import json
import os
import sys
import time
import urllib.parse

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from authz_matrix import MAILPIT, call, j, login  # noqa: E402

st = json.load(open(os.environ["STATE"]))
fx = json.load(open(os.environ["FIXTURES"]))
A, B = st["ownerA"], st["ownerB"]
tA, tB = login(A), login(B)
tCA, tCB = login(st["custA"]), login(st["custB"])
results = []


def check(name, ok, detail):
    results.append((name, "PASS" if ok else "FAIL", detail))
    print(f"{'PASS' if ok else 'FAIL'}  {name} — {detail}")


def mail_count(addr):
    code, txt = call("GET", f"{MAILPIT}/api/v1/search?query=" + urllib.parse.quote("to:" + addr))
    return ((j(txt) or {}).get("messages_count")) or len((j(txt) or {}).get("messages") or [])


# (g) rate limits ------------------------------------------------------------------
codes = [call("POST", "/api/public/auth/login", {"email": "nobody-mx@matrix.test", "password": "x" * 10}, retries=1)[0]
         for _ in range(30)]
check("rate limit: 30 rapid logins", 429 in codes, f"429s={codes.count(429)} first={codes[:3]}")

time.sleep(15)   # let the sign-in bucket refill, or every reset request is a 429
before = mail_count(st["custA"]["email"])
for _ in range(8):
    call("POST", "/api/public/auth/password/forgot", {"email": st["custA"]["email"]}, retries=1)
time.sleep(4)
sent = mail_count(st["custA"]["email"]) - before
check("password reset mail bombing (8 requests)", sent <= 1, f"reset mails delivered={sent}")

codes = [call("POST", "/api/public/support/tickets", {}, retries=1)[0] for _ in range(25)]
check("rate limit: anonymous support form", 429 in codes, f"429s={codes.count(429)}")

# (e) business logic -----------------------------------------------------------------
ref = fx.get("support_ref")
if ref:
    c, _ = call("GET", f"/api/support/tickets/{ref}", token=tCA)
    check("customer A reads customer B's support ticket", c in (403, 404), f"status={c}")
    c, _ = call("GET", f"/api/public/support/tickets/{ref}?t=forged", retries=1)
    check("guest ticket link with a forged signature", c in (401, 403, 404, 429), f"status={c}")

appt = fx.get("appointment_uuid")
if appt:
    c, _ = call("POST", f"/api/customer/bookings/{appt}/cancel", {}, tCA)
    check("customer A cancels customer B's booking", c in (403, 404), f"status={c}")
    c, _ = call("POST", "/api/reviews", {"businessId": B["businessId"], "appointmentId": appt, "rating": 1,
                                        "comment": "matrix: not my visit"}, tCA)
    check("review for a visit the customer did not have", c >= 400, f"status={c}")

if fx.get("promo_code"):
    c, txt = call("GET", f"/api/customer/promo/validate?businessId={A['businessId']}&code={fx['promo_code']}", token=tCA)
    body = j(txt) or {}
    check("salon B promo code at salon A", c >= 400 or body.get("valid") is False, f"status={c} body={txt[:80]}")

if fx.get("gift_code"):
    c, txt = call("GET", f"/api/gift-cards/{fx['gift_code']}?businessId={A['businessId']}", token=tA)
    check("owner A looks up salon B's gift card", c in (403, 404), f"status={c}")
    c, txt = call("POST", f"/api/gift-cards/{fx['gift_code']}/redeem?businessId={A['businessId']}", {"amount": 0.01}, tA)
    check("owner A spends salon B's gift card", c in (400, 403, 404), f"status={c}")

c, txt = call("POST", "/api/payment-confirmation", {"businessId": B["businessId"], "items": [
    {"name": "matrix negative", "unitPrice": -50, "quantity": -3}], "tenders": [{"method": "CASH", "amount": 0}]}, tB)
total = (j(txt) or {}).get("totalAmount")
check("till: negative price / quantity", c >= 400 or (total is not None and float(total) >= 0), f"status={c} total={total}")

phish = f"mx-phish-{st['stamp']}@matrix.test"
c, _ = call("POST", "/api/notifications/booking-event", {"eventType": "BOOKING_CONFIRMED", "clientEmail": phish,
            "clientName": "Victim", "businessName": "Your bank", "serviceMessage": "Verify at http://evil.example"}, tCA)
time.sleep(3)
check("customer triggers a branded email to any address", c in (401, 403) and mail_count(phish) == 0,
      f"status={c} mails={mail_count(phish)}")

# (f) uploads ------------------------------------------------------------------------
def upload(name, data, ctype):
    boundary = "mxboundary"
    body = (f"--{boundary}\r\nContent-Disposition: form-data; name=\"purpose\"\r\n\r\nREVIEW\r\n"
            f"--{boundary}\r\nContent-Disposition: form-data; name=\"file\"; filename=\"{name}\"\r\n"
            f"Content-Type: {ctype}\r\n\r\n").encode() + data + f"\r\n--{boundary}--\r\n".encode()
    return call("POST", "/api/uploads", raw=body, ctype=f"multipart/form-data; boundary={boundary}", token=tCA)[0]

check("upload: HTML renamed .png", upload("x.png", b"<html><script>alert(1)</script></html>", "image/png") == 400, "")
check("upload: SVG with script", upload("x.svg", b"<svg xmlns='http://www.w3.org/2000/svg' onload='alert(1)'/>", "image/svg+xml") == 400, "")
c, _ = call("GET", "/api/public/uploads/..%2f..%2fetc%2fpasswd", retries=1)
check("upload path traversal", c in (400, 404), f"status={c}")

# authn edge cases -------------------------------------------------------------------
hdr = base64.urlsafe_b64encode(b'{"alg":"none","typ":"JWT"}').rstrip(b"=").decode()
pl = base64.urlsafe_b64encode(json.dumps({"iss": "booksy", "aud": "booksy-api", "sub": "x", "userId": 1,
                                          "role": "ADMIN", "exp": 9999999999}).encode()).rstrip(b"=").decode()
c, _ = call("GET", "/api/admin/stats", token=f"{hdr}.{pl}.")
check("alg=none ADMIN token", c == 401, f"status={c}")
parts = tCA.split(".")
forged = parts[0] + "." + base64.urlsafe_b64encode(json.dumps({**json.loads(base64.urlsafe_b64decode(parts[1] + "==")),
                                                              "role": "ADMIN"}).encode()).rstrip(b"=").decode() + "." + parts[2]
c, _ = call("GET", "/api/admin/stats", token=forged)
check("customer token with role edited to ADMIN", c == 401, f"status={c}")

fails = [r for r in results if r[1] == "FAIL"]
print(f"\n{len(results)} checks, {len(fails)} failed")
json.dump(results, open(os.path.join(os.environ.get("OUT", "/work/out"), "abuse.json"), "w"), indent=1)
sys.exit(1 if fails else 0)
