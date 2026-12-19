# OrderFlow

A checkout API has to reserve stock and authorize a simulated payment even when another process restarts. Three Spring Boot 4.1.4 services use separate PostgreSQL databases and a Kafka 3.9.1 KRaft broker. Acknowledging an HTTP request means the order and first command are durable. The customer sees CONFIRMED only after inventory acknowledges finalization.

```mermaid
flowchart LR
 User --> Orders
 Orders <--> O[(Orders and outbox)]
 Orders <--> K[Kafka]
 K <--> Inventory
 K <--> Payments
 Inventory <--> I[(Stock and holds)]
 Payments <--> P[(Authorizations and voids)]
```

## Boundaries

One Java 17 artifact supports three independent deployments. A runtime profile activates exactly one business handler. Each process uses its own data source and Flyway migrations. Under src/main/java/com/orderflow, Orders.java orchestrates the saga, Inventory.java performs guarded decrements, Payments.java simulates decisions, Event.java defines the versioned wire contract and Bus.java implements the shared JPA outbox and transactional deduplication. Database invariants live under src/main/resources/db. The [operating guide](docs/operations.md) includes schemas, event flow, restart behavior and dead-letter recovery.

## Run the isolated demo

From the repository root with Python 3.10 and Docker Compose v2 installed, run the following in PowerShell or Bash. On Windows with the Python launcher substitute `py -3.10` for `python`. Start with a fresh project database. The setup script generates random local credentials once and refuses to replace an existing file.

```sh
python scripts/setup.py
docker compose up --build --wait
```

For the automated demonstration and benchmark use a disposable local stack. These scripts interrupt services and write synthetic records. On Linux with Chrome, from a fresh Python environment run

```sh
python -m pip install -r requirements.lock
python -m benchmarks.run
docker compose down
```

The shutdown command keeps the database volume. Never commit the generated environment or share its contents. The runner writes synthetic screenshots and JSON to ignored `evidence/`. See [operations and design](docs/operations.md), [measured results](benchmarks/results.json) and [verification](docs/verification.md).

## Try a checkout

Create a product through the inventory [Swagger UI](http://127.0.0.1:18201/swagger-ui/index.html) using the generated administrator key. Submit its SKU at http://127.0.0.1:18200 and refresh the timeline. Compare a successful order with the protected reject scenario. For automation send Idempotency-Key on POST /api/v1/orders. Reusing a key for changed input returns 409. Use /api/v1/payments/order/{id} on port 18202 to verify the result. Run `./mvnw clean spotless:check verify` with Docker for JUnit, Mockito and Testcontainers coverage.

![Confirmed checkout](docs/screenshots/confirmed.png)
![Failed payment and compensation](docs/screenshots/failed.png)
![Container health and Kafka topics](docs/screenshots/services.png)

## Limits and next steps

Delivery is at least once. Outbox publishing retains a database lock until broker acknowledgement. Consumers absorb redelivery using unique event IDs. A prolonged outage may require controlled replay. Use an isolated machine with synthetic data. The checkout API accepts a client-supplied total, handles one line and has no user identity layer. Administrative controls require a key. Real payment processing, multi-broker failover, authenticated customers and long-term event archival are outside this demonstration.

## Results

Five JUnit tests and one Compose workflow passed. All 90 measured checkouts confirmed. At 10 clients the two runs completed 15.11 and 18.10 orders/s. In a separate 12-order race for three units, three orders confirmed and nine were rejected. Recovery from broker and publisher interruption took 16.413 seconds from restart. Read the [dependency findings](docs/security.md) before considering deployment.

## Corrective release

The coordinated Boot 4.1.4 migration uses Spring Framework 7.0.12, Jackson 3, explicit Flyway auto-configuration, springdoc 3.1.1 and Testcontainers 2. The [Spring XSLT advisory](https://spring.io/security/cve-2026-47884/) and [SSE fragment advisory](https://spring.io/security/cve-2026-47890/) cover 6.2.19 and 7.0.x through 7.0.8. Earlier dependency reports describe the previous build. Each Linux verification workflow deploys an ephemeral Compose environment, checks readiness, runs the Python acceptance workloads and tears it down. Download evidence for the current SBOM, dependency scan, application image scan and measurements. The checked-in benchmarks/results.json remains historical. Scans are informational. No external production deployment is performed.
