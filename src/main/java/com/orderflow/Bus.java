package com.orderflow;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

interface Handler {
  void accept(Event event);
}

@Component
class Bus {
  public JdbcTemplate database() {
    return db;
  }

  public KafkaTemplate<String, String> publisher() {
    return kafka;
  }

  final JdbcTemplate db;
  final ObjectMapper json;
  final Envelopes envelopes;
  final KafkaTemplate<String, String> kafka;

  Bus(
      JdbcTemplate db,
      ObjectMapper json,
      Envelopes envelopes,
      KafkaTemplate<String, String> kafka) {
    this.db = db;
    this.json = json;
    this.envelopes = envelopes;
    this.kafka = kafka;
  }

  String encode(Event e) {
    try {
      return json.writeValueAsString(e);
    } catch (Exception ex) {
      throw new IllegalArgumentException("invalid envelope");
    }
  }

  Event parse(String raw) {
    try {
      var e = json.readValue(raw, Event.class);
      if (e.schemaVersion() != 1
          || e.eventId() == null
          || e.payload() == null
          || e.aggregateId() == null
          || e.correlationId() == null
          || e.timestamp() == null
          || e.type() == null) throw new IllegalArgumentException();
      return e;
    } catch (Exception ex) {
      throw new IllegalArgumentException("unsupported envelope");
    }
  }

  void emit(String topic, Event event) {
    envelopes.save(new Envelope(event, topic, encode(event)));
  }

  @Scheduled(fixedDelay = 80)
  @Transactional
  public void publish() {
    var batch =
        db.queryForList(
            """
 select * from outbox o where sent is null and due<=now() and attempts<8
 and not exists(select 1 from outbox p where p.aggregate_id=o.aggregate_id and p.sequence<o.sequence and p.sent is null)
 order by sequence limit 20 for update skip locked
 """);
    for (var row : batch) {
      var id = row.get("id");
      try {
        kafka
            .send(
                (String) row.get("topic"),
                row.get("aggregate_id").toString(),
                (String) row.get("body"))
            .get(8, TimeUnit.SECONDS);
      } catch (Exception ex) {
        if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
        db.update(
            "update outbox set error=?,due=now()+interval '1 second'*least(30,power(2,attempts)),attempts=attempts+1 where id=?",
            ex.getClass().getSimpleName(),
            id);
        break;
      }
      db.update("update outbox set sent=clock_timestamp(),error=null where id=?", id);
    }
  }
}

@Component
class Inbox {
  final Bus bus;
  final Handler handler;

  Inbox(Bus bus, Handler handler) {
    this.bus = bus;
    this.handler = handler;
  }

  @KafkaListener(topics = "${ROLE}")
  @Transactional
  public void consume(String body) {
    Event e = bus.parse(body);
    if (bus.database()
            .update(
                "insert into processed_events(id,aggregate_id) values(?,?) on conflict do nothing",
                e.eventId(),
                e.aggregateId())
        == 1) handler.accept(e);
  }

  @KafkaListener(topics = "${ROLE}.DLT", groupId = "${ROLE}-inspection")
  @Transactional
  public void failure(String body) {
    var id = UUID.nameUUIDFromBytes(body.getBytes(StandardCharsets.UTF_8));
    bus.database()
        .update(
            "insert into dead_letters(id,body) values(?,?) on conflict(id) do update set replayed=null,received=now()",
            id,
            body);
  }
}

@RestController
@RequestMapping("/ops")
class Operations {
  final Bus bus;

  @Value("${ADMIN_KEY}")
  String key;

  @Value("${ROLE}")
  String role;

  Operations(Bus bus) {
    this.bus = bus;
  }

  void require(String token) {
    if (key.length() < 32
        || token == null
        || !java.security.MessageDigest.isEqual(
            key.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8)))
      throw new ResponseStatusException(HttpStatus.FORBIDDEN);
  }

  @GetMapping("/outbox")
  List<?> pending(@RequestHeader("X-Admin") String token) {
    require(token);
    return bus.database()
        .queryForList(
            "select id,aggregate_id,attempts,due,error from outbox where sent is null order by sequence limit 100");
  }

  @PostMapping("/outbox/{id}")
  int retry(@RequestHeader("X-Admin") String token, @PathVariable UUID id) {
    require(token);
    return bus.database()
        .update("update outbox set attempts=0,due=now() where sent is null and id=?", id);
  }

  @GetMapping("/dead")
  List<?> dead(@RequestHeader("X-Admin") String token) {
    require(token);
    return bus.database()
        .queryForList(
            "select * from dead_letters where replayed is null order by received limit 100");
  }

  @PostMapping("/dead/{id}/replay")
  @Transactional
  public void replay(@RequestHeader("X-Admin") String token, @PathVariable UUID id)
      throws Exception {
    require(token);
    String raw =
        bus.database()
            .queryForObject(
                "select body from dead_letters where id=? and replayed is null for update",
                String.class,
                id);
    var e = bus.parse(raw);
    bus.publisher().send(role, e.aggregateId().toString(), raw).get(8, TimeUnit.SECONDS);
    bus.database().update("update dead_letters set replayed=now() where id=?", id);
  }

  @PostMapping("/duplicate/{id}")
  public void duplicate(@RequestHeader("X-Admin") String token, @PathVariable UUID id)
      throws Exception {
    require(token);
    var row =
        bus.database()
            .queryForMap(
                "select * from outbox where aggregate_id=? and sent is not null order by sequence limit 1",
                id);
    bus.publisher()
        .send((String) row.get("topic"), id.toString(), (String) row.get("body"))
        .get(8, TimeUnit.SECONDS);
  }
}
