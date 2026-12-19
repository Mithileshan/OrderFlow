package com.orderflow;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public record Event(
    UUID eventId,
    String type,
    int schemaVersion,
    UUID aggregateId,
    UUID correlationId,
    UUID causationId,
    Instant timestamp,
    Item payload) {
  public record Item(
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,40}") String sku,
      @Min(1) @Max(10000) int qty,
      @NotNull @Positive @Digits(integer = 13, fraction = 2) BigDecimal amount,
      @NotNull @Pattern(regexp = "normal|reject|temporary") String scenario) {}

  public Event next(String kind) {
    return new Event(
        UUID.randomUUID(), kind, 1, aggregateId, correlationId, eventId, Instant.now(), payload);
  }

  static Event root(UUID id, Item item) {
    String trace = org.slf4j.MDC.get("correlation");
    return new Event(
        UUID.randomUUID(),
        "Created",
        1,
        id,
        trace == null ? id : UUID.fromString(trace),
        null,
        Instant.now(),
        item);
  }
}
