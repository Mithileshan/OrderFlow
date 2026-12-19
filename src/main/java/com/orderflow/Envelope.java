package com.orderflow;

import jakarta.persistence.*;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

@Entity
@Table(name = "outbox")
class Envelope {
  @Id UUID id;
  UUID aggregateId;
  String body;
  String topic;

  protected Envelope() {}

  Envelope(Event e, String topic, String json) {
    id = e.eventId();
    aggregateId = e.aggregateId();
    body = json;
    this.topic = topic;
  }
}

interface Envelopes extends JpaRepository<Envelope, UUID> {}
