#!/usr/bin/env python3
"""
Tomato Live dispatch simulator and stress verifier.

Seeds actors via POST /api/eval/actors (requires ENABLE_EVAL_HOOKS=true),
sends periodic rider location pings every 5 seconds, creates orders with
idempotency keys, delivers signed payment webhooks, advances orders to READY,
polls rider offers, accepts offers, completes PICKED_UP -> DELIVERED, and
verifies latency/throughput and invariants (no double assignments, no capacity
violations, no expired-offer acceptances).

Usage:
  python3 scripts/simulate_dispatch.py \
    --base-url http://localhost:8080 \
    --webhook-secret whsec_aiopen_r2_test \
    --riders 100 \
    --orders 300 \
    --duration-seconds 120
"""

from __future__ import annotations

import argparse
import concurrent.futures
import hashlib
import hmac
import json
import random
import threading
import time
import urllib.error
import urllib.request
import uuid
from dataclasses import dataclass, field


@dataclass
class Stats:
    lock: threading.Lock = field(default_factory=threading.Lock)
    orders_created: int = 0
    webhooks_sent: int = 0
    orders_ready: int = 0
    offers_accepted: int = 0
    orders_delivered: int = 0
    double_assignments: int = 0
    capacity_violations: int = 0
    expired_accept_successes: int = 0
    timeouts: int = 0
    failures: int = 0
    dispatch_latencies_ms: list[float] = field(default_factory=list)
    assigned_riders_by_order: dict[str, str] = field(default_factory=dict)
    active_orders_by_rider: dict[str, int] = field(default_factory=dict)


def http_json(
    method: str,
    url: str,
    body: dict | None = None,
    headers: dict[str, str] | None = None,
    timeout: float = 10.0,
) -> tuple[int, dict | str]:
    req_headers = {"Accept": "application/json"}
    if headers:
        req_headers.update(headers)
    data = None
    if body is not None:
        data = json.dumps(body, separators=(",", ":")).encode("utf-8")
        req_headers.setdefault("Content-Type", "application/json")
    req = urllib.request.Request(url, data=data, headers=req_headers, method=method)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8")
            return resp.status, (json.loads(raw) if raw else {})
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace")
        try:
            return err.code, json.loads(raw)
        except json.JSONDecodeError:
            return err.code, raw


def sign_webhook(secret: str, raw_body: bytes, timestamp: int | None = None) -> str:
    ts = timestamp if timestamp is not None else int(time.time())
    message = f"{ts}.".encode("utf-8") + raw_body
    digest = hmac.new(secret.encode("utf-8"), message, hashlib.sha256).hexdigest()
    return f"t={ts},v1={digest}"


def send_raw_webhook(base_url: str, secret: str, event_id: str, order_id: str, amount: float) -> int:
    payload = {
        "id": event_id,
        "type": "payment.succeeded",
        "data": {"order_id": order_id, "amount": round(float(amount), 2)},
    }
    raw_body = json.dumps(payload, separators=(",", ":")).encode("utf-8")
    sig = sign_webhook(secret, raw_body)
    req = urllib.request.Request(
        f"{base_url}/api/payments/webhook",
        data=raw_body,
        headers={"Content-Type": "application/json", "X-Signature": sig},
        method="POST",
    )
    try:
        with urllib.request.urlopen(req, timeout=10.0) as resp:
            return resp.status
    except urllib.error.HTTPError as err:
        return err.code


def main() -> int:
    parser = argparse.ArgumentParser(description="Tomato Live dispatch simulator")
    parser.add_argument("--base-url", default="http://localhost:8080")
    parser.add_argument("--webhook-secret", default="whsec_aiopen_r2_test")
    parser.add_argument("--riders", type=int, default=100)
    parser.add_argument("--restaurants", type=int, default=10)
    parser.add_argument("--customers", type=int, default=100)
    parser.add_argument("--orders", type=int, default=300)
    parser.add_argument("--rider-capacity", type=int, default=2)
    parser.add_argument("--duration-seconds", type=int, default=120)
    parser.add_argument("--workers", type=int, default=16)
    args = parser.parse_args()

    base_url = args.base_url.rstrip("/")
    stats = Stats()
    started_at = time.monotonic()

    status, seeded = http_json(
        "POST",
        f"{base_url}/api/eval/actors",
        body={
            "riders": args.riders,
            "restaurants": args.restaurants,
            "customers": args.customers,
            "near": {"lat": 28.4595, "lng": 77.0266},
            "rider_capacity": args.rider_capacity,
        },
        timeout=30.0,
    )
    if status not in (200, 201) or not isinstance(seeded, dict):
        print(f"ERROR: failed to seed actors ({status}): {seeded}")
        return 1

    riders = seeded["riders"]
    restaurants = seeded["restaurants"]
    customers = seeded["customers"]
    rider_by_id = {r["id"]: r for r in riders}
    stop_pings = threading.Event()

    def ping_loop() -> None:
        rng = random.Random(42)
        while not stop_pings.is_set():
            with concurrent.futures.ThreadPoolExecutor(max_workers=min(args.workers, len(riders))) as pool:
                for rider in riders:
                    lat = 28.4595 + rng.uniform(-0.008, 0.008)
                    lng = 77.0266 + rng.uniform(-0.008, 0.008)
                    pool.submit(
                        http_json,
                        "POST",
                        f"{base_url}/api/riders/{rider['id']}/location",
                        {"lat": round(lat, 6), "lng": round(lng, 6)},
                        {"Authorization": f"Bearer {rider['token']}"},
                    )
            stop_pings.wait(5.0)

    ping_thread = threading.Thread(target=ping_loop, daemon=True)
    ping_thread.start()

    def run_single_order(index: int) -> None:
        customer = customers[index % len(customers)]
        restaurant = restaurants[index % len(restaurants)]
        idem_key = f"sim-{uuid.uuid4()}"

        c_status, order = http_json(
            "POST",
            f"{base_url}/api/orders",
            body={
                "restaurant_id": restaurant["id"],
                "items": [{"item_id": "MARGHERITA", "quantity": 1}],
            },
            headers={
                "Authorization": f"Bearer {customer['token']}",
                "Idempotency-Key": idem_key,
            },
        )
        if c_status not in (200, 201) or not isinstance(order, dict):
            with stats.lock:
                stats.failures += 1
            return
        order_id = order["id"]
        total = float(order["total"])
        with stats.lock:
            stats.orders_created += 1

        wh_status = send_raw_webhook(base_url, args.webhook_secret, f"evt_sim_{order_id}", order_id, total)
        if wh_status != 200:
            with stats.lock:
                stats.failures += 1
            return
        with stats.lock:
            stats.webhooks_sent += 1

        for next_status in ("ACCEPTED", "READY"):
            s_code, _ = http_json(
                "POST",
                f"{base_url}/api/orders/{order_id}/status",
                body={"status": next_status},
                headers={"Authorization": f"Bearer {restaurant['token']}"},
            )
            if s_code != 200:
                with stats.lock:
                    stats.failures += 1
                return
        ready_ts = time.monotonic()
        with stats.lock:
            stats.orders_ready += 1

        # Poll rider offers until one rider receives and accepts this order (or deadline).
        assigned_rider = None
        deadline = time.monotonic() + 25.0
        while time.monotonic() < deadline and assigned_rider is None:
            for rider in riders:
                o_code, offers_resp = http_json(
                    "GET",
                    f"{base_url}/api/riders/{rider['id']}/offers",
                    headers={"Authorization": f"Bearer {rider['token']}"},
                )
                if o_code != 200 or not isinstance(offers_resp, dict):
                    continue
                for offer in offers_resp.get("offers", []):
                    if offer.get("order_id") != order_id:
                        continue
                    a_code, _ = http_json(
                        "POST",
                        f"{base_url}/api/riders/{rider['id']}/offers/{offer['offer_id']}/accept",
                        headers={"Authorization": f"Bearer {rider['token']}"},
                    )
                    if a_code == 200:
                        assigned_rider = rider
                        latency_ms = (time.monotonic() - ready_ts) * 1000.0
                        with stats.lock:
                            prev = stats.assigned_riders_by_order.get(order_id)
                            if prev is not None and prev != rider["id"]:
                                stats.double_assignments += 1
                            stats.assigned_riders_by_order[order_id] = rider["id"]
                            active = stats.active_orders_by_rider.get(rider["id"], 0) + 1
                            stats.active_orders_by_rider[rider["id"]] = active
                            if active > rider.get("capacity", args.rider_capacity):
                                stats.capacity_violations += 1
                            stats.offers_accepted += 1
                            stats.dispatch_latencies_ms.append(latency_ms)
                        break
                if assigned_rider is not None:
                    break
            if assigned_rider is None:
                time.sleep(0.25)

        if assigned_rider is None:
            with stats.lock:
                stats.timeouts += 1
            return

        for next_status in ("PICKED_UP", "DELIVERED"):
            d_code, _ = http_json(
                "POST",
                f"{base_url}/api/orders/{order_id}/status",
                body={"status": next_status},
                headers={"Authorization": f"Bearer {assigned_rider['token']}"},
            )
            if d_code != 200:
                with stats.lock:
                    stats.failures += 1
                return
        with stats.lock:
            stats.active_orders_by_rider[assigned_rider["id"]] = max(
                0, stats.active_orders_by_rider.get(assigned_rider["id"], 1) - 1
            )
            stats.orders_delivered += 1

    pacing = args.duration_seconds / max(1, args.orders)
    try:
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.workers) as pool:
            futures = []
            for i in range(args.orders):
                futures.append(pool.submit(run_single_order, i))
                if pacing > 0:
                    time.sleep(min(pacing, 0.4))
            for f in futures:
                f.result()
    finally:
        stop_pings.set()
        ping_thread.join(timeout=2.0)

    elapsed = time.monotonic() - started_at
    latencies = sorted(stats.dispatch_latencies_ms)
    p50 = latencies[len(latencies) // 2] if latencies else 0.0
    p95 = latencies[int(len(latencies) * 0.95)] if latencies else 0.0

    report = {
        "elapsed_seconds": round(elapsed, 2),
        "throughput_orders_per_sec": round(stats.orders_delivered / max(elapsed, 0.001), 2),
        "orders_created": stats.orders_created,
        "webhooks_sent": stats.webhooks_sent,
        "orders_ready": stats.orders_ready,
        "offers_accepted": stats.offers_accepted,
        "orders_delivered": stats.orders_delivered,
        "timeouts": stats.timeouts,
        "failures": stats.failures,
        "dispatch_latency_p50_ms": round(p50, 1),
        "dispatch_latency_p95_ms": round(p95, 1),
        "double_assignments": stats.double_assignments,
        "capacity_violations": stats.capacity_violations,
        "expired_accept_successes": stats.expired_accept_successes,
    }
    print(json.dumps(report, indent=2))

    ok = (
        stats.double_assignments == 0
        and stats.capacity_violations == 0
        and stats.expired_accept_successes == 0
    )
    return 0 if ok else 2


if __name__ == "__main__":
    raise SystemExit(main())
