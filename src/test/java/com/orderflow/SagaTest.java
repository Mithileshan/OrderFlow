package com.orderflow;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SagaTest {
  @Test
  void guards() {
    assertFalse(Saga.allowed("PAYING", "CONFIRMED"));
    assertTrue(Saga.allowed("FINALIZING", "CONFIRMED"));
    assertFalse(Saga.allowed("CONFIRMED", "COMPENSATING"));
  }

  @Test
  void envelope() {
    var e = Event.root(UUID.randomUUID(), new Event.Item("red", 1, BigDecimal.ONE, "normal"));
    var cmd = e.next("Reserve");
    assertEquals(1, cmd.schemaVersion());
    assertEquals(e.eventId(), cmd.causationId());
    assertEquals(e.correlationId(), cmd.correlationId());
    assertNotEquals(e.eventId(), cmd.eventId());
  }

  @Test
  void invalidVersion() {
    var handler = mock(Handler.class);
    var inbox =
        new Inbox(
            new Bus(null, new com.fasterxml.jackson.databind.ObjectMapper(), null, null), handler);
    assertThrows(IllegalArgumentException.class, () -> inbox.consume("{\"schemaVersion\":5}"));
    verifyNoInteractions(handler);
  }
}
