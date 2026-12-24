#!/usr/bin/env python3
"""
End-to-end live smoke test covering health, /docs, eval actors, order creation,
raw-body HMAC payment webhook + duplicate replay, status updates, SSE /track,
and POST /api/support/ask (Gemini tool calling).

Usage:
  python3 scripts/smoke_live.py --base-url http://localhost:8080
"""

from __future__ import annotations

import argparse
import hashlib
import hmac
import json
import time
import urllib.error
import urllib.request
import uuid


def http_json(method: str, url: str, body: dict | None = None, headers: dict[str, str] | None = None) -> tuple[int, dict | str]:
    req_headers = {"Accept": "application/json"}
    if headers:
        req_headers.update(headers)
    data = None
    if body is not None:
        data = json.dumps(body, separators=(",", ":")).encode("utf-8")
        req_headers.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=20.0) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        try:
            return err.code, json.loads(raw)
        except json.JSONDecodeError:
            return err.code, raw


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--webhook-secret", default="whsec_aiopen_r2_test")
    args = parser.parse_args()
    base = args.base_url.rstrip("/")

    # 1. Health & /docs
    code, health = http_json("GET", f"{base}/api/health")
    print(f"[health] HTTP {code}: {health}")
    if code != 200:
        return 1

    with urllib.request.urlopen(f"{base}/docs", timeout=10.0) as resp:
        print(f"[docs]   HTTP {resp.status}")

    # 2. Eval actors
    code, actors = http_json(
        "POST",
        f"{base}/api/eval/actors",
        {
            "riders": 2,
            "restaurants": 1,
            "customers": 1,
            "near": {"lat": 28.4595, "lng": 77.0266},
            "rider_capacity": 2,
        },
    )
    print(f"[actors] HTTP {code}")
    if code not in (200, 201):
        print(actors)
        return 1
    customer = actors["customers"][0]
    restaurant = actors["restaurants"][0]

    # 3. Create order
    code, order = http_json(
        "POST",
        f"{base}/api/orders",
        {"restaurant_id": restaurant["id"], "items": [{"item_id": "MARGHERITA", "quantity": 1}]},
        {"Authorization": f"Bearer {customer['token']}", "Idempotency-Key": f"smoke-{uuid.uuid4()}"},
    )
    print(f"[order]  HTTP {code}: id={order.get('id')} status={order.get('status')} total={order.get('total')}")
    if code not in (200, 201):
        return 1
    order_id = order["id"]

    # 4. Signed webhook + duplicate replay
    wh_payload = json.dumps(
        {
            "id": f"evt_smoke_{order_id}",
            "type": "payment.succeeded",
            "data": {"order_id": order_id, "amount": float(order["total"])},
        },
        separators=(",", ":"),
    ).encode("utf-8")
    ts = int(time.time())
    sig = hmac.new(args.webhook_secret.encode("utf-8"), f"{ts}.".encode("utf-8") + wh_payload, hashlib.sha256).hexdigest()
    wh_headers = {"Content-Type": "application/json", "X-Signature": f"t={ts},v1={sig}"}
    for label in ("webhook-1", "webhook-dup"):
        req = urllib.request.Request(f"{base}/api/payments/webhook", data=wh_payload, headers=wh_headers, method="POST")
        with urllib.request.urlopen(req, timeout=10.0) as resp:
            print(f"[{label}] HTTP {resp.status}: {resp.read().decode('utf-8')}")

    # 5. Advance to ACCEPTED -> READY
    for status in ("ACCEPTED", "READY"):
        code, body = http_json(
            "POST",
            f"{base}/api/orders/{order_id}/status",
            {"status": status},
            {"Authorization": f"Bearer {restaurant['token']}"},
        )
        print(f"[status {status}] HTTP {code}: status={body.get('status')}")

    # 6. SSE /track initial snapshot
    sse_req = urllib.request.Request(
        f"{base}/api/orders/{order_id}/track",
        headers={"Authorization": f"Bearer {customer['token']}", "Accept": "text/event-stream"},
    )
    with urllib.request.urlopen(sse_req, timeout=10.0) as resp:
        ctype = resp.headers.get("Content-Type", "")
        lines = []
        for _ in range(4):
            line = resp.readline().decode("utf-8")
            lines.append(line.rstrip())
            if line in ("\n", "\r\n", ""):
                if any("data:" in l for l in lines):
                    break
        print(f"[sse]    HTTP {resp.status}, Content-Type={ctype}, first_event={lines}")

    # 7. Support /ask (real Gemini tool calling)
    code, support = http_json(
        "POST",
        f"{base}/api/support/ask",
        {"order_id": order_id, "question": "Where is my order and why is it taking time?"},
        {"Authorization": f"Bearer {customer['token']}"},
    )
    print(f"[support] HTTP {code}:")
    print(json.dumps(support, indent=2))
    return 0 if code == 200 else 1


if __name__ == "__main__":
    raise SystemExit(main())
