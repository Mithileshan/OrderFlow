package com.orderflow;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("payments")
@RequestMapping("/api/v1/payments")
class Payments implements Handler {
  final Bus bus;
  final Operations ops;
  final Set<UUID> first = ConcurrentHashMap.newKeySet();
  volatile boolean unavailable;

  Payments(Bus bus, Operations ops) {
    this.bus = bus;
    this.ops = ops;
  }

  @PostMapping("/fault")
  public void fault(@RequestHeader("X-Admin") String token, @RequestParam boolean enabled) {
    ops.require(token);
    unavailable = enabled;
  }

  @GetMapping("/{id}")
  public Map<String, Object> one(@PathVariable UUID id) {
    return bus.database().queryForMap("select * from payments where id=?", id);
  }

  @GetMapping("/order/{id}")
  public Map<String, Object> order(@PathVariable UUID id) {
    return bus.database()
        .queryForMap(
            "select p.*,(select count(*) from attempts a where a.payment_id=p.id) as attempts from payments p where order_id=?",
            id);
  }

  public void accept(Event e) {
    if (unavailable) throw new IllegalStateException("Provider unavailable");
    var id = e.aggregateId();
    var db = bus.database();
    if (e.type().equals("Authorize") && e.payload().scenario().equals("temporary") && first.add(id))
      throw new IllegalStateException("Temporary failure");
    first.remove(id);
    var payment = UUID.randomUUID();
    if (e.type().equals("Void")) {
      db.update(
          "insert into payments values(?,?,?,'VOIDED') on conflict do nothing",
          payment,
          id,
          e.payload().amount());
      for (var reversed :
          db.queryForList(
              "update payments set status='VOIDED' where order_id=? and status='AUTHORIZED' returning id",
              UUID.class,
              id)) db.update("insert into reversals(payment_id) values(?)", reversed);
      bus.emit("orders", e.next("Voided"));
      return;
    }
    if (!e.type().equals("Authorize")) throw new IllegalArgumentException();
    boolean approved = !e.payload().scenario().equals("reject");
    String status = approved ? "AUTHORIZED" : "DECLINED";
    if (db.update(
            "insert into payments values(?,?,?,?) on conflict do nothing",
            payment,
            id,
            e.payload().amount(),
            status)
        == 0) return;
    db.update("insert into attempts(payment_id,decision) values(?,?)", payment, status);
    bus.emit("orders", e.next(approved ? "Authorized" : "Declined"));
  }
}
