# Verification and benchmark report

[Hosted workflow](https://github.com/Mithileshan/OrderFlow/actions/runs/50428428767) on 2026-12-19T01:59:36.565748+00:00 at `a8f7aebbb523ecd3addaf4314468860549a55e01`. Linux-7.0.0-1024-azure-x86_64-with-glibc2.43, AMD EPYC 9V45 96-Core Processor, 4 logical CPUs, MemTotal:       16366600 kB. Python driver 3.10.22.

Three unit/contract tests, two Testcontainers checks and one independent end-to-end suite passed. The suite checked idempotent submissions, a changed-key conflict, duplicate Kafka messages, stock limits, payment rollback, temporary provider failure, poison-message routing and replay, failed void recovery, hold expiry, cancellation and saga timeout. Two deadlines were advanced by test-only SQL. The [service snapshot](screenshots/services.png) renders actual Compose and Kafka CLI output. The [Swagger view](screenshots/swagger.png) comes from the running API.

Compose defaults with one JVM per role, three partitions per topic and an 80 ms publisher delay. Functional checkouts warm the services before the 12-way stock race. Two 15-order runs per load level follow. Completion latency spans submission to a terminal observation, including 150 ms polling. Separate submission p50 and p95 values are in JSON. A stopped broker forced an observed outbox send failure. The harness killed the publisher process before restoring Kafka and the service. Recovery includes container startup until confirmation.

| Scenario | Requests | Clients | Operations/s | p50 ms | p95 ms | OK | Rejected | Errors |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| last three units | 12 | 12 | 21.75 | 409.91 | 548.74 | 3 | 9 | 0 |
| checkout | 15 | 1 | 2.55 | 328.36 | 478.61 | 15 | 0 | 0 |
| checkout | 15 | 1 | 2.62 | 323.79 | 487.08 | 15 | 0 | 0 |
| checkout | 15 | 4 | 10.33 | 325.49 | 478.97 | 15 | 0 | 0 |
| checkout | 15 | 4 | 8.42 | 485.67 | 491.13 | 15 | 0 | 0 |
| checkout | 15 | 10 | 18.1 | 330.54 | 510.55 | 15 | 0 | 0 |
| checkout | 15 | 10 | 15.11 | 497.26 | 516.81 | 15 | 0 | 0 |

Each row is a separate closed-loop run on a shared CI machine. Latency includes the driver and loopback HTTP. These small samples cannot predict production traffic. See [machine-readable results](../benchmarks/results.json) and [reproduction instructions](../README.md#run-the-isolated-demo).

Recovery took 16.413 s. The database check found 0 duplicate payment or reservation rows. Runtime openjdk 17.0.21.1 2026-11-17
OpenJDK Runtime Environment Temurin-17.0.21.1+2 (build 17.0.21.1+2)
OpenJDK 64-Bit Server VM Temurin-17.0.21.1+2 (build 17.0.21.1+2, mixed mode, sharing). See [security notes](security.md).
