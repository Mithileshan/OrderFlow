# OrderFlow operating guide

## Setup and API

Compose creates three PostgreSQL 17 instances with separate credentials and named data volumes, one local KRaft broker and three processes. A Spring profile selects each service's controllers, message handler, consumer group and Flyway scripts. Each can be restarted or scaled independently using the same artifact. The development broker retains its log on stop/start. Recreating its container can lose history. Use persistent replicated storage, ACLs and encrypted connections before deploying outside a trusted network.

Use the dashboard on http://127.0.0.1:18200. Each port exposes /swagger-ui/index.html, /actuator/health/readiness and /actuator/metrics. The optional X-Admin value comes from the generated ADMIN_KEY. Keep these loopback ports private. Order ownership and user accounts are outside this demo.

| Port | Route under /api/v1 | Inputs and outcome |
|---|---|---|
| 18201 | POST /products | X-Admin and {"sku":"desk","name":"Standing desk","stock":5} |
| 18201 | GET /products or /products/desk/inventory | Catalog or available units |
| 18201 | POST /products/desk/stock-adjustments | X-Admin and {"delta":2}. A negative resulting balance conflicts. |
| 18200 | POST /orders | Idempotency-Key and {"sku":"desk","qty":1,"amount":29.00,"scenario":"normal"}. Returns 202. |
| 18200 | GET /orders, /orders/{id} or /orders/{id}/timeline | Recent orders, current state or ordered transition log |
| 18200 | POST /orders/{id}/cancel | Only while reserving or paying |
| 18202 | GET /payments/{id} or /payments/order/{id} | Simulated decision and payment identity |

After creating a product, enter its SKU and submit from the dashboard. Refresh until confirmed. Use the admin field with reject to observe restoration, temporary to trigger one transient error, or request more units than available. Never enter payment information. Amount represents the total in one demo currency. The order line is deliberately limited to one SKU.

## Saga and data ownership

```mermaid
sequenceDiagram
 participant O as Orders
 participant I as Inventory
 participant P as Payments
 O->>I: Reserve
 I-->>O: Reserved
 O->>P: Authorize
 alt Approved
 P-->>O: Authorized
 O->>I: Finalize
 I-->>O: Finalized
 O->>O: CONFIRMED
 else Declined or timed out
 O->>I: Release
 O->>P: Void
 I-->>O: Released
 P-->>O: Voided
 O->>O: FAILED or CANCELLED
 end
```

Orders, one order_items row, the scoped saga deadline, unique submission key, status history and initial outbox commit together. Transaction-scoped advisory locking serializes one key. A changed body yields 409. A locked order row and a transition table guard the coordinator. Inventory holds units with one conditional decrement. Its stock constraint rejects negative adjustments. A reservation row keyed by order makes release terminal, even if release arrives before reserve. Scheduled expiry and release compete for that same row. Finalization checks the deadline again. Payments has a unique order ID, decision attempts and one reversal per payment. A void arriving before authorization leaves a tombstone. A decline remains a decline. Stock adjustments and history use independent append-only rows. The three services never query each other's database.

## Contract and delivery

Messages are UTF-8 JSON keyed by aggregateId on orders, inventory or payments, each with three partitions. Event.java defines eventId, type, schemaVersion (1), aggregateId (order UUID), correlationId, causationId, timestamp (UTC) and payload (sku, qty, amount, scenario). New commands inherit correlation and point to their triggering event. Cancellation and timeout start new command chains. Unknown schema versions go to the topic's .DLT. Deploy compatible readers before adding writers.

```mermaid
flowchart TD
  Poll --> Claim{Insert processed ID}
  Claim -->|duplicate| Return[Return and commit offset]
  Claim -->|new| Update[Business mutation and outgoing envelope]
  Update --> Commit[Commit database]
  Commit --> Return
  Update -->|exception| Rollback[Rollback including claim]
  Rollback --> Retry[Bounded exponential retries then DLT]
```

Spring Kafka acknowledges a record after the transactional listener returns. The unique claim rolls back with business failures. Stale results cannot advance a terminal saga. The JPA outbox and JDBC business statements share the transaction manager and data source. The publisher locks due rows with SKIP LOCKED and blocks later unsent messages for the same aggregate. Waiting for acks inside a transaction trades lock duration for simple recovery. A process may die after Kafka accepts a message and before marking it sent, so delivery is at least once.

```mermaid
flowchart LR
  Pending --> Publish --> Ack
  Ack --> Mark[Mark sent and commit]
  Ack --> Crash --> Restart --> Pending
  Publish -->|broker offline| Backoff --> Pending
```

## Recovery

1. Inspect readiness, order timeline and structured logs by correlation ID. Check docker compose ps and the Kafka consumer groups with docker compose exec kafka /opt/kafka/bin/kafka-consumer-groups.sh --bootstrap-server localhost:9092 --all-groups --describe.
2. GET /ops/outbox on the affected process with X-Admin. After eight failed publisher attempts fix broker availability and POST /ops/outbox/{id}. A blocked aggregate intentionally waits behind its first pending message.
3. Consumers back off from 250 ms, doubling until the retry budget expires. For a controlled outage POST /api/v1/payments/fault?enabled=true with X-Admin. Submit an order and inspect GET /ops/dead on the payment service. Disable the fault, then POST /ops/dead/{id}/replay. Replay publishes the original ID and waits for the broker. Acknowledged replay can still fail business processing. Inspect the timeline and queue again. Incompatible payloads require a compatible reader. Use POST /ops/duplicate/{orderId} to resend the first published message for a controlled duplicate test.
4. Default hold and saga deadlines are 40 and 60 seconds. A timeout triggers release and void. A failed compensation remains COMPENSATING until both replies arrive. Restore the service, retry failed outbox rows or replay the failed command as above. Never force a terminal state. Reconcile reserved units and authorization status.
5. Back up databases before upgrades. Run Flyway through service startup, check probes, then enable traffic. Use docker compose stop and start for interruption experiments. The benchmark uses a fresh stack and accelerates two deadlines via test-only SQL. Its measurements include polling.

For Windows builds use mvnw.cmd clean verify. On Unix use ./mvnw clean verify. Docker is needed for StorageTest. Without Docker, select SagaTest for a unit-only run. The Python harness expects the Chrome channel, Linux /proc and Docker Compose. CI publishes the CycloneDX dependency inventory, high/critical Trivy findings and JUnit reports.
