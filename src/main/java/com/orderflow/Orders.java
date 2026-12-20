package com.orderflow;

import jakarta.validation.Valid;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@Profile("orders")
@RequestMapping("/api/v1/orders")
class OrderApi {
  final Saga saga;
  final Operations ops;

  OrderApi(Saga saga, Operations ops) {
    this.saga = saga;
    this.ops = ops;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.ACCEPTED)
  public Map<String, Object> submit(
      @RequestHeader("Idempotency-Key") String key,
      @Valid @RequestBody Event.Item item,
      @RequestHeader(value = "X-Admin", required = false) String token) {
    if (key.isBlank() || key.length() > 150) throw new IllegalArgumentException();
    if (!item.scenario().equals("normal")) ops.require(token);
    return saga.create(key, item);
  }

  @GetMapping
  public List<?> list() {
    return saga.database().queryForList("select * from orders order by created desc limit 200");
  }

  @GetMapping("/{id}")
  public Map<String, Object> status(@PathVariable UUID id) {
    return saga.get(id);
  }

  @GetMapping("/{id}/timeline")
  public List<?> timeline(@PathVariable UUID id) {
    return saga.database().queryForList("select * from history where order_id=? order by seq", id);
  }

  @PostMapping("/{id}/cancel")
  public void cancel(@PathVariable UUID id) {
    saga.cancel(id);
  }
}

@Service
@Profile("orders")
class Saga implements Handler {
  public JdbcTemplate database() {
    return db;
  }

  final Bus bus;
  final JdbcTemplate db;

  @Value("${SAGA_SECONDS:90}")
  int ttl;

  Saga(Bus b) {
    bus = b;
    db = b.database();
  }

  Map<String, Object> get(UUID id) {
    var rows =
        db.queryForList(
            "select o.*,i.sku,i.qty,i.amount,i.scenario,s.reason from orders o join order_items i on o.id=i.order_id join sagas s on o.id=s.order_id where o.id=?",
            id);
    if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return rows.get(0);
  }

  static Event.Item item(Map<String, Object> r) {
    return new Event.Item(
        (String) r.get("sku"),
        (int) r.get("qty"),
        (java.math.BigDecimal) r.get("amount"),
        (String) r.get("scenario"));
  }

  @Transactional
  public Map<String, Object> create(String key, Event.Item p) {
    db.queryForList("select pg_advisory_xact_lock(hashtextextended(?,0))", key);
    var found =
        db.queryForList("select order_id from idempotency_keys where token=?", UUID.class, key);
    if (!found.isEmpty()) {
      var r = get(found.get(0));
      var old = item(r);
      if (!old.sku().equals(p.sku())
          || old.qty() != p.qty()
          || old.amount().compareTo(p.amount()) != 0
          || !old.scenario().equals(p.scenario()))
        throw new ResponseStatusException(HttpStatus.CONFLICT);
      return r;
    }
    UUID id = UUID.randomUUID();
    db.update("insert into orders(id,status) values(?,'RESERVING')", id);
    db.update(
        "insert into order_items values(?,?,?,?,?)",
        id,
        p.sku(),
        p.qty(),
        p.amount(),
        p.scenario());
    db.update("insert into idempotency_keys values(?,?)", key, id);
    db.update(
        "insert into sagas(order_id,deadline) values(?,now()+?*interval '1 second')", id, ttl);
    history(id, "RESERVING", "Created");
    bus.emit("inventory", Event.root(id, p).next("Reserve"));
    return get(id);
  }

  void history(UUID id, String state, String cause) {
    db.update("insert into history(order_id,state,reason) values(?,?,?)", id, state, cause);
  }

  static boolean allowed(String from, String to) {
    return switch (from) {
      case "RESERVING" -> Set.of("PAYING", "REJECTED", "COMPENSATING").contains(to);
      case "PAYING" -> Set.of("FINALIZING", "COMPENSATING").contains(to);
      case "FINALIZING" -> Set.of("CONFIRMED", "COMPENSATING").contains(to);
      case "COMPENSATING" -> Set.of("CANCELLED", "FAILED").contains(to);
      default -> false;
    };
  }

  String lock(UUID id) {
    return db.queryForObject("select status from orders where id=? for update", String.class, id);
  }

  void move(Event e, String next) {
    var id = e.aggregateId();
    if (!allowed(lock(id), next)) throw new IllegalArgumentException("transition");
    db.update("update orders set status=? where id=?", next, id);
    history(id, next, e.type());
  }

  void compensate(Event e) {
    move(e, "COMPENSATING");
    db.update("update sagas set reason=? where order_id=?", e.type(), e.aggregateId());
    bus.emit("inventory", e.next("Release"));
    bus.emit("payments", e.next("Void"));
  }

  @Transactional
  public void cancel(UUID id) {
    String state = lock(id);
    if (state == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    if (!Set.of("RESERVING", "PAYING").contains(state))
      throw new ResponseStatusException(HttpStatus.CONFLICT);
    compensate(Event.root(id, item(get(id))).next("Cancelled"));
  }

  @Scheduled(fixedDelay = 1000)
  @Transactional
  public void timeout() {
    for (var id :
        db.queryForList(
            "select id from orders join sagas on id=order_id where deadline<now() and status in ('RESERVING','PAYING','FINALIZING') limit 20 for update of orders skip locked",
            UUID.class)) compensate(Event.root(id, item(get(id))).next("Timeout"));
  }

  public void accept(Event e) {
    var id = e.aggregateId();
    var state = lock(id);
    if (state.equals("COMPENSATING")) {
      if (e.type().equals("Released") || e.type().equals("Voided")) {
        db.update(
            "update sagas set released=released or ?,voided=voided or ? where order_id=?",
            e.type().equals("Released"),
            e.type().equals("Voided"),
            id);
        history(id, state, e.type());
        var s = db.queryForMap("select * from sagas where order_id=?", id);
        if ((boolean) s.get("released") && (boolean) s.get("voided"))
          move(e, s.get("reason").equals("Cancelled") ? "CANCELLED" : "FAILED");
      }
      return;
    }
    switch (state + ":" + e.type()) {
      case "RESERVING:Reserved" -> {
        move(e, "PAYING");
        bus.emit("payments", e.next("Authorize"));
      }
      case "RESERVING:Insufficient" -> move(e, "REJECTED");
      case "PAYING:Authorized" -> {
        move(e, "FINALIZING");
        bus.emit("inventory", e.next("Finalize"));
      }
      case "FINALIZING:Finalized" -> move(e, "CONFIRMED");
      case "RESERVING:Expired",
              "PAYING:Declined",
              "PAYING:Expired",
              "FINALIZING:Expired",
              "FINALIZING:Lost" ->
          compensate(e);
      default -> {} // Ignore stale results after cancellation or completion.
    }
  }
}
