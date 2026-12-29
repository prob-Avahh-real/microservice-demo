# microservice-demo-java

Zero-dependency Spring Cloud walkthrough: Eureka, Config Server, Gateway, Order, Inventory, plus a Capacitor Android client. No Docker, Nacos, MySQL, Redis, or message broker. Five JVM processes and in-memory H2.

Chinese README with the full trade-off log: [README.md](README.md).

## What this repo is for

A Staff Backend interview artifact that shows distributed-systems choices with runnable evidence, including the failure paths.

```
Client → api-gateway :8080 → order-service :8081 → inventory-service :8082
                 \ Eureka :8761 / Config :8888 /
```

## Guarantees that are actually tested

| Guarantee | Mechanism | Evidence |
|-----------|-----------|----------|
| Retrying `POST /api/orders` with the same `Idempotency-Key` does not create a second order or deduct twice | Unique key on the order row; inventory ledger keyed by `deductionId=orderNo` | Unit/integration tests; `e2e.sh` #9 |
| Reusing a key with a different body is rejected | Fingerprint `sku:quantity` | HTTP 409 `IDEMPOTENCY_CONFLICT`; `e2e.sh` #10 |
| If inventory was deducted and the order cannot complete, stock is restored | Orchestrated saga + idempotent `/inventory/restore` | Chaos `failAfterDeduct`; `e2e.sh` #11 |
| If the deduct call times out after inventory committed, the order is completed forward, not marked failed | Deduction lookup after technical failure | Chaos `timeout-after-deduct`; `e2e.sh` #12 |
| If the outcome is still unknown, the order stays `PENDING` (`remaining=-1`) | In-process recovery job retries lookup / compensation | Unit test `placeOrder_pendingWhenOutcomeUnknown` |
| Business rejection is not a circuit-breaker failure | `REJECTED` returned without throwing | Existing three-way result contract; `e2e.sh` #4 and #7 |
| `X-Trace-Id` travels Gateway → Order → Inventory | Gateway `WebFilter`, servlet filters, Feign interceptor, MDC restored across the circuit-breaker thread hop | `e2e.sh` #13 and #14 |

These guarantees last only while the processes live. H2 is in-memory: a restart drops orders, stock, ledger rows, and idempotency keys.

## What this is not

- Not XA / 2PC, and not a durable outbox. The saga log is the order row plus the inventory deduction ledger.
- Not authenticated. Chaos and `_reset` endpoints are open, which is acceptable only for a local demo.
- CORS is limited to localhost, the Android emulator host, and Capacitor origins. LAN IPs for a physical device are not pre-allowed.
- `/actuator/prometheus` is exposed. No Prometheus server, Grafana, Zipkin, or OpenTelemetry collector is bundled.
- `Idempotency-Key` is optional so older clients still work. A retry without a key can still create a second order.

## Run

Requires JDK 21 and Maven. Docker is not required.

```bash
bash scripts/lint-sh.sh
mvn -B clean install          # 37 tests
bash scripts/run-all.sh
bash scripts/e2e.sh           # 14 assertions, non-zero exit on failure
bash scripts/stop-all.sh
```

Place an order:

```bash
curl -X POST http://localhost:8080/api/orders \
  -H 'Content-Type: application/json' \
  -H 'Idempotency-Key: demo-order-001' \
  -H 'X-Trace-Id: demo-trace-001' \
  -d '{"sku":"MONITOR","quantity":3}'
```

## Result contract

| status | Meaning |
|--------|---------|
| `CREATED` | Stock deducted and order completed, including forward recovery after a timeout |
| `REJECTED` | Business rejection; upstream was healthy |
| `DEGRADED` | Technical failure and ledger lookup confirmed stock was **not** deducted |
| `PENDING` | Technical failure and lookup also failed; outcome unknown |
| `COMPENSATED` | Stock had been deducted; compensation restored it |

`quantity <= 0` is HTTP 400. A business “no” is HTTP 200 with `REJECTED`. Mixing those two is treated as a contract bug.

## Verified locally (this change)

- `bash scripts/lint-sh.sh` → exit 0
- `mvn -B clean install` → BUILD SUCCESS, 37 tests (inventory 14 / order 19 / gateway 4)
- `bash scripts/e2e.sh` → 14/14 PASS
- `cd mobile && npm test` → 14/14 PASS

Android on-device install is still unverified: this environment has no emulator image and no attached device.
