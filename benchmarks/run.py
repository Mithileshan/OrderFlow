import math
import time
import uuid
from pathlib import Path

import requests

from .common import command, measure, report, screenshots, wait

root = "http://127.0.0.1:18200"
orders = root + "/api/v1/orders"
inventory = root[:-1] + "1"
payments = root[:-1] + "2"
products = inventory + "/api/v1/products"
pay = payments + "/api/v1/payments"
admin = {
    "X-Admin": dict(x.split("=", 1) for x in Path(".env").read_text().splitlines())[
        "ADMIN_KEY"
    ]
}


def call(url, body=None, headers=None, method=None):
    r = requests.request(
        method or ("POST" if body is not None else "GET"),
        url,
        json=body,
        headers=headers,
        timeout=25,
    )
    if not r.ok:
        raise AssertionError((url, r.status_code))
    return r.json() if r.content else None


def compose(*args):
    return command("docker", "compose", *args)


def ready(host):
    def test():
        try:
            return requests.get(host + "/actuator/health/readiness", timeout=2).ok
        except requests.RequestException:
            return False

    wait(test, 150)


def sql(role, statement):
    return compose(
        "exec", "-T", role + "db", "psql", "-U", "postgres", "-Atc", statement
    )


def newsku(n):
    sku = "kit-" + uuid.uuid4().hex[:7]
    call(products, dict(name="Field kit", sku=sku, stock=n), admin)
    return sku


def stock(sku):
    return call(products + "/" + sku + "/inventory")["available"]


def submit(sku, scenario="normal", key=None):
    return call(
        orders,
        dict(sku=sku, qty=1, amount=29, scenario=scenario),
        {**admin, "Idempotency-Key": key or uuid.uuid4().hex},
    )["id"]


def status(id):
    return call(orders + "/" + id)["status"]


def until(id, *states):
    wait(lambda: status(id) in states, 125)
    return status(id)


def payment(id):
    return call(pay + "/order/" + id)


def evidence_page(page, title, lines):
    page.set_content(
        "<style>body{background:#122535;color:#d7eff5;font:19px/1.65 monospace;padding:40px}h1{color:#6ce0bd}pre{white-space:pre-wrap}</style><h1></h1><pre></pre>"
    )
    page.locator("h1").evaluate("(e,t)=>e.textContent=t", title)
    page.locator("pre").evaluate("(e,t)=>e.textContent=t", lines)


def compensation_outage():
    # Force both the authorization and its compensation to exhaust delivery.
    sku = newsku(1)
    call(pay + "/fault?enabled=true", {}, admin)
    try:
        order = submit(sku)

        def letters():
            return [
                row
                for row in call(payments + "/ops/dead", headers=admin)
                if order in row["body"]
            ]

        wait(lambda: len(letters()) == 1, 25)
        until(order, "PAYING")
        call(orders + "/" + order + "/cancel", {})
        wait(lambda: len(letters()) == 2, 25)
        assert status(order) == "COMPENSATING"
        pending = letters()
    finally:
        call(pay + "/fault?enabled=false", {}, admin)
    for row in sorted(pending, key=lambda x: "Void" not in x["body"]):
        call(payments + "/ops/dead/" + row["id"] + "/replay", {}, admin)
    until(order, "CANCELLED")
    assert payment(order)["status"] == "VOIDED" and payment(order)["attempts"] == 0
    assert stock(sku) == 1
    print("Compensation replay and stale authorization passed", flush=True)


def main():
    for host in [root, inventory, payments]:
        ready(host)
    sku = newsku(1000)
    key = uuid.uuid4().hex
    ok = submit(sku, key=key)
    assert ok == submit(sku, key=key)
    assert (
        requests.post(
            orders,
            json=dict(sku=sku, qty=2, amount=29, scenario="normal"),
            headers={"Idempotency-Key": key},
            timeout=5,
        ).status_code
        == 409
    )
    until(ok, "CONFIRMED")
    assert [x["state"] for x in call(orders + "/" + ok + "/timeline")] == [
        "RESERVING",
        "PAYING",
        "FINALIZING",
        "CONFIRMED",
    ]
    for host in [root, inventory, payments]:
        call(host + "/ops/duplicate/" + ok, {}, admin)
    until(submit(sku, "temporary"), "CONFIRMED")
    assert stock(sku) == 998 and payment(ok)["attempts"] == 1
    failed = submit(sku, "reject")
    until(failed, "FAILED")
    assert stock(sku) == 998 and payment(failed)["status"] == "DECLINED"
    assert requests.post(orders + "/" + ok + "/cancel", timeout=5).status_code == 409
    cap = newsku(3)

    def race(_):
        result = until(submit(cap), "CONFIRMED", "REJECTED")
        return "ok" if result == "CONFIRMED" else "conflict"

    limited = measure("last three units", 12, 12, race)
    assert limited["success"] == 3 and limited["rejected"] == 9 and stock(cap) == 0
    print(
        "Success, temporary failure, duplicates, rejection and contention passed",
        flush=True,
    )
    call(pay + "/fault?enabled=true", {}, admin)
    dead = submit(sku)
    wait(lambda: call(payments + "/ops/dead", headers=admin))
    letter = call(payments + "/ops/dead", headers=admin)[0]
    call(pay + "/fault?enabled=false", {}, admin)
    call(payments + "/ops/dead/" + letter["id"] + "/replay", {}, admin)
    until(dead, "CONFIRMED")
    print("Dead letter replay passed", flush=True)
    compensation_outage()
    rows = [limited]
    for clients in (1, 4, 10):
        for rep in range(2):
            latencies = []

            def flow(_):
                start = time.perf_counter()
                id = submit(sku)
                latencies.append((time.perf_counter() - start) * 1000)
                until(id, "CONFIRMED")
                return "ok"

            row = measure("checkout", 15, clients, flow)
            row.update(
                submit_p50_ms=round(sorted(latencies)[7], 2),
                submit_p95_ms=round(
                    sorted(latencies)[math.ceil(len(latencies) * 0.95) - 1], 2
                ),
            )
            rows.append(row)
    assert stock(sku) == 907
    print("Benchmark passed", flush=True)
    compose("stop", "payments")
    cancelled = submit(sku)
    until(cancelled, "PAYING")
    call(orders + "/" + cancelled + "/cancel", {})
    # Delay a second authorization while inventory expires.
    expired = submit(sku)
    until(expired, "PAYING")
    sql(
        "inventory",
        "update reservations set expires=now()-interval '1 second' where order_id='"
        + expired
        + "'",
    )
    until(expired, "COMPENSATING")
    timed = submit(sku)
    until(timed, "PAYING")
    sql(
        "orders",
        "update sagas set deadline=now()-interval '1 second' where order_id='"
        + timed
        + "'",
    )
    until(timed, "COMPENSATING")
    compose("start", "payments")
    ready(payments)
    until(cancelled, "CANCELLED")
    until(expired, "FAILED")
    until(timed, "FAILED")
    assert (
        payment(expired)["status"] == "VOIDED"
        and int(sql("payments", "select count(*) from reversals")) >= 3
        and stock(sku) == 907
    )
    print(
        "Consumer restart, cancellation, expiration, timeout and reversal passed",
        flush=True,
    )
    compose("stop", "kafka")
    pending = submit(sku)
    wait(lambda: any(m["attempts"] for m in call(root + "/ops/outbox", headers=admin)))
    compose("kill", "orders")
    start = time.monotonic()
    compose("start", "kafka")
    compose("start", "orders")
    ready(root)
    try:
        until(pending, "CONFIRMED")
    except AssertionError:
        print(call(orders + "/" + pending + "/timeline"))
        for host in [root, inventory, payments]:
            print(call(host + "/ops/outbox", headers=admin))
        raise
    recovery = round(time.monotonic() - start, 3)
    assert stock(sku) == 906 and payment(pending)["attempts"] == 1
    duplicate = sum(
        int(sql(db, "select count(*)-count(distinct order_id) from " + table))
        for db, table in [("inventory", "reservations"), ("payments", "payments")]
    )
    assert duplicate == 0
    topics = compose(
        "exec",
        "-T",
        "kafka",
        "/opt/kafka/bin/kafka-topics.sh",
        "--bootstrap-server",
        "localhost:9092",
        "--list",
    )
    health = compose("ps", "--format", "{{.Service}}  {{.State}}  {{.Health}}")
    report(
        rows,
        recovery_seconds=recovery,
        duplicate_operations=duplicate,
        topics=topics,
        health=health,
        runtime=compose("exec", "-T", "orders", "java", "--version"),
    )

    def browser(page, shot):
        for id, state in [(ok, "CONFIRMED"), (failed, "FAILED")]:
            page.locator('#orders option[value="' + id + '"]').wait_for(
                state="attached"
            )
            page.select_option("#orders", id)
            page.wait_for_function(
                "document.querySelector('#state').textContent==='" + state + "'"
            )
            shot(state.lower())
        evidence_page(
            page,
            "OrderFlow / Docker Compose and Kafka",
            health + "\n\nKafka topics\n" + topics,
        )
        shot("services")

    screenshots(root, browser, "/swagger-ui/index.html")


if __name__ == "__main__":
    main()
