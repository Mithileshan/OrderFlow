package com.orderflow;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("inventory")
@RequestMapping("/api/v1/products")
class Inventory implements Handler {
  final Bus bus;
  final Operations ops;

  @Value("${HOLD_SECONDS:45}")
  int ttl;

  Inventory(Bus bus, Operations ops) {
    this.bus = bus;
    this.ops = ops;
  }

  record Product(
      @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{1,40}") String sku,
      @NotBlank String name,
      @Min(0) int stock) {}

  record Adjustment(int delta) {}

  @PostMapping
  @Transactional
  public void create(@RequestHeader("X-Admin") String token, @RequestBody @Valid Product p) {
    ops.require(token);
    bus.database().update("insert into products values(?,?)", p.sku(), p.name());
    bus.database().update("insert into stock values(?,?)", p.sku(), p.stock());
  }

  @GetMapping
  public List<?> list() {
    return bus.database()
        .queryForList("select * from products join stock using(sku) order by sku limit 100");
  }

  @GetMapping("/{sku}/inventory")
  public Map<String, Object> count(@PathVariable String sku) {
    return bus.database().queryForMap("select * from stock where sku=?", sku);
  }

  @PostMapping("/{sku}/stock-adjustments")
  @Transactional
  public void adjust(
      @PathVariable String sku, @RequestHeader("X-Admin") String token, @RequestBody Adjustment a) {
    ops.require(token);
    count(sku);
    bus.database().update("update stock set available=available+? where sku=?", a.delta(), sku);
    bus.database().update("insert into adjustments(sku,delta) values(?,?)", sku, a.delta());
  }

  void restore(Map<String, Object> row) {
    bus.database()
        .update(
            "update stock set available=available+? where sku=?", row.get("qty"), row.get("sku"));
  }

  @Scheduled(fixedDelay = 500)
  @Transactional
  public void expire() {
    for (var row :
        bus.database()
            .queryForList(
                "update reservations set status='EXPIRED' where status='HELD' and expires<=now() returning *")) {
      restore(row);
      bus.emit("orders", bus.parse((String) row.get("request")).next("Expired"));
    }
  }

  public void accept(Event e) {
    var id = e.aggregateId();
    var p = e.payload();
    var db = bus.database();
    int inserted =
        db.update(
            "insert into reservations values(?,?,?,'NEW',now()+?*interval '1 second',?) on conflict do nothing",
            id,
            p.sku(),
            p.qty(),
            ttl,
            bus.encode(e));
    var row =
        db.queryForMap(
            "select *,expires>clock_timestamp() as live from reservations where order_id=? for update",
            id);
    String state = (String) row.get("status");
    String reply;
    switch (e.type()) {
      case "Reserve" -> {
        if (inserted == 0) return;
        boolean ok =
            db.update(
                    "update stock set available=available-? where sku=? and available>=?",
                    p.qty(),
                    p.sku(),
                    p.qty())
                == 1;
        state = ok ? "HELD" : "DENIED";
        reply = ok ? "Reserved" : "Insufficient";
      }
      case "Release" -> {
        if (state.equals("HELD") || state.equals("SOLD")) restore(row);
        state = "RELEASED";
        reply = "Released";
      }
      case "Finalize" -> {
        if (state.equals("HELD") && (boolean) row.get("live")) state = "SOLD";
        reply = state.equals("SOLD") ? "Finalized" : "Lost";
      }
      default -> throw new IllegalArgumentException();
    }
    db.update("update reservations set status=? where order_id=?", state, id);
    bus.emit("orders", e.next(reply));
  }
}
