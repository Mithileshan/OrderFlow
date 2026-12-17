# OrderFlow - Distributed Order Processing

**Status: Planned.** This repository contains the project proposal only. Implementation has not started.

## Objective

Keep orders consistent when inventory or payment operations fail midway through checkout.

## Proposed technology stack

Java, Spring Boot, Kafka, PostgreSQL and Docker Compose

## Planned architecture

An order service will record each state change and outgoing event in one transaction. A saga coordinator will request stock reservations and payment authorization, then release stock if authorization fails.

## Planned features

- Deduplicate repeated checkout requests.
- Trace an order across services by correlation ID.
- Replay failed events and test compensation paths.
