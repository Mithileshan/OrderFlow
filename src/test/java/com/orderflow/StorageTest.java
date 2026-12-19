package com.orderflow;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.kafka.KafkaContainer;

@Testcontainers
class StorageTest {
  @Container static PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:17-alpine");
  @Container static KafkaContainer broker = new KafkaContainer("apache/kafka:3.9.1");

  @Test
  void rollbackAndUniqueDelivery() throws Exception {
    org.flywaydb.core.Flyway.configure()
        .dataSource(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword())
        .locations("classpath:db/common", "classpath:db/orders")
        .load()
        .migrate();
    try (var c = DriverManager.getConnection(pg.getJdbcUrl(), pg.getUsername(), pg.getPassword());
        var s = c.createStatement()) {
      c.setAutoCommit(false);
      s.execute("insert into orders(status,id) values('RESERVING',gen_random_uuid())");
      s.execute(
          "insert into outbox(id,aggregate_id,topic,body) values(gen_random_uuid(),gen_random_uuid(),'inventory','{}')");
      c.rollback();
      var result =
          s.executeQuery("select (select count(*) from orders)+(select count(*) from outbox)");
      assertTrue(result.next());
      assertEquals(0, result.getInt(1));
      s.execute(
          "insert into processed_events(id,aggregate_id) values(gen_random_uuid(),gen_random_uuid())");
      assertThrows(
          SQLException.class,
          () -> s.execute("insert into processed_events select * from processed_events"));
    }
  }

  @Test
  void brokerHasController() throws Exception {
    try (var admin =
        org.apache.kafka.clients.admin.Admin.create(
            Map.of("bootstrap.servers", broker.getBootstrapServers()))) {
      assertNotNull(admin.describeCluster().controller().get());
    }
  }
}
