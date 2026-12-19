package com.orderflow;

import java.util.stream.Stream;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.*;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.*;
import org.springframework.kafka.listener.*;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.backoff.ExponentialBackOff;

@SpringBootApplication
@EnableScheduling
public class Application {
  public static void main(String[] args) {
    SpringApplication.run(Application.class, args);
  }

  @Bean
  KafkaAdmin.NewTopics topics() {
    return new KafkaAdmin.NewTopics(
        Stream.of("orders", "inventory", "payments", "orders.DLT", "inventory.DLT", "payments.DLT")
            .map(t -> TopicBuilder.name(t).partitions(3).replicas(1).build())
            .toArray(org.apache.kafka.clients.admin.NewTopic[]::new));
  }

  @Bean
  DefaultErrorHandler kafkaErrors(KafkaTemplate<String, String> kafka) {
    var dlt =
        new DeadLetterPublishingRecoverer(
            kafka, (r, e) -> new TopicPartition(r.topic() + ".DLT", r.partition()));
    dlt.setFailIfSendResultIsError(true);
    var backoff = new ExponentialBackOff(250, 2);
    backoff.setMaxElapsedTime(1700);
    var handler = new DefaultErrorHandler(dlt, backoff);
    handler.addNotRetryableExceptions(IllegalArgumentException.class);
    return handler;
  }
}
