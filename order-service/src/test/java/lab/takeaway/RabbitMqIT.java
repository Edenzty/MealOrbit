package lab.takeaway;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.*;
import org.springframework.amqp.core.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.*;

@SpringBootTest(
    properties = {
      "spring.datasource.url=jdbc:h2:mem:rabbit-acceptance;MODE=MySQL;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=15000",
      "takeaway.jobs.enabled=false",
      "takeaway.messaging.mode=rabbitmq",
      "takeaway.messaging.automatic=false"
    })
class RabbitMqIT {
  static final String NS = "takeaway.acceptance." + UUID.randomUUID();
  @Autowired BrokerOutbox bridge;
  @Autowired OrderService orders;
  @Autowired CommerceData d;
  final OrderService.Actor north = new OrderService.Actor("north", 1, true);

  @DynamicPropertySource
  static void settings(DynamicPropertyRegistry registry) {
    if (System.getenv("TAKEAWAY_RABBIT_PASSWORD") == null)
      throw new IllegalStateException("explicit_local_broker_required");
    registry.add("spring.rabbitmq.port", () -> "5678");
    registry.add("spring.rabbitmq.username", () -> System.getenv("TAKEAWAY_RABBIT_USER"));
    registry.add("spring.rabbitmq.password", () -> System.getenv("TAKEAWAY_RABBIT_PASSWORD"));
    registry.add("takeaway.messaging.namespace", () -> NS);
  }

  String order() {
    return (String)
        orders
            .create(north, List.of(new OrderService.Item("N01", 1)), UUID.randomUUID().toString())
            .get("order_id");
  }

  int count(String oid) {
    return d.db.queryForObject(
        "SELECT COUNT(*) FROM delivery_notifications WHERE order_id=?", Integer.class, oid);
  }

  void await(BooleanSupplier condition) throws Exception {
    long end = System.nanoTime() + Duration.ofSeconds(12).toNanos();
    while (System.nanoTime() < end) {
      if (condition.getAsBoolean()) return;
      Thread.sleep(40);
    }
    fail("Real broker delivery did not finish before deadline");
  }

  @Test
  void actualBrokerRoundtripAndDuplicateDeliveryHaveOneDatabaseEffect() throws Exception {
    String oid = order();
    bridge.publish(north, false);
    await(() -> count(oid) == 1);
    String payload =
        (String)
            d.orders.outbox(north).stream()
                .filter(r -> ((String) r.get("PAYLOAD")).contains(oid))
                .findFirst()
                .orElseThrow()
                .get("PAYLOAD");
    long before = bridge.deliveries.get();
    bridge.broker.send(
        NS + ".events",
        "order.event",
        new Message(payload.getBytes(StandardCharsets.UTF_8), new MessageProperties()));
    await(() -> bridge.deliveries.get() > before);
    assertEquals(1, count(oid));
  }

  @Test
  void consumerCommitThenLostAcknowledgementIsRedeliveredWithoutDuplicateProjection()
      throws Exception {
    String oid = order();
    long before = bridge.deliveries.get();
    bridge.loseConsumerAckOnce.set(true);
    bridge.publish(north, false);
    await(() -> bridge.deliveries.get() >= before + 2 && count(oid) == 1);
    assertEquals(1, count(oid));
  }

  @Test
  void brokerAcceptanceThenLostPublisherConfirmationLeavesOutboxRetryable() throws Exception {
    String oid = order();
    assertEquals(
        "injected_confirm_lost_after_broker_acceptance",
        assertThrows(OrderService.Problem.class, () -> bridge.publish(north, true)).code);
    await(() -> count(oid) == 1);
    assertEquals(
        1,
        d.db.queryForObject(
            "SELECT COUNT(*) FROM outbox WHERE status='PENDING' AND payload LIKE ?",
            Integer.class,
            "%" + oid + "%"));
    bridge.publish(north, false);
    await(() -> count(oid) == 1);
    assertEquals(1, count(oid));
  }

  @Test
  void unroutablePublishCannotMarkOutboxSent() throws Exception {
    String oid = order();
    assertEquals(
        "broker_nack_or_unroutable",
        assertThrows(
                OrderService.Problem.class,
                () -> bridge.publishRoute(north, false, "unbound.routing.key"))
            .code);
    assertEquals(0, count(oid));
    assertEquals(
        1,
        d.db.queryForObject(
            "SELECT COUNT(*) FROM outbox WHERE status='PENDING' AND payload LIKE ?",
            Integer.class,
            "%" + oid + "%"));
    bridge.publish(north, false);
    await(() -> count(oid) == 1);
  }

  @Test
  void malformedPayloadIsRetainedInDeadLetterQueue() throws Exception {
    byte[] poison = "not-valid-json".getBytes(StandardCharsets.UTF_8);
    bridge.broker.send(NS + ".events", "order.event", new Message(poison, new MessageProperties()));
    Message dead = bridge.broker.receive(NS + ".dead-letters", 8000);
    assertNotNull(dead);
    assertArrayEquals(poison, dead.getBody());
    assertNotNull(dead.getMessageProperties().getHeaders().get("x-death"));
  }

  @Test
  void repeatedTransientFailureHasBrokerEnforcedDeliveryLimit() throws Exception {
    String oid = order();
    bridge.failBeforeCommitAttempts.set(20);
    try {
      bridge.publish(north, false);
      Message dead = bridge.broker.receive(NS + ".dead-letters", 10000);
      assertNotNull(dead);
      assertTrue(new String(dead.getBody(), StandardCharsets.UTF_8).contains(oid));
      assertNotNull(dead.getMessageProperties().getHeaders().get("x-death"));
      assertEquals(0, count(oid));
    } finally {
      bridge.failBeforeCommitAttempts.set(0);
    }
  }
}
