package lab.takeaway;

import com.rabbitmq.client.Channel;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.*;
import org.springframework.amqp.core.*;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "takeaway.messaging.mode", havingValue = "rabbitmq")
public class BrokerOutbox {
  final CommerceData d;
  final RabbitTemplate broker;
  final String namespace;
  final boolean automatic;
  final AtomicLong deliveries = new AtomicLong();
  final AtomicBoolean loseConsumerAckOnce = new AtomicBoolean();
  final AtomicInteger failBeforeCommitAttempts = new AtomicInteger();
  volatile String lastError = "";

  BrokerOutbox(
      CommerceData d,
      RabbitTemplate broker,
      @Value("${takeaway.messaging.namespace:takeaway.v4}") String namespace,
      @Value("${takeaway.messaging.automatic:true}") boolean automatic) {
    this.d = d;
    this.broker = broker;
    this.namespace = namespace;
    this.automatic = automatic;
  }

  @Scheduled(fixedDelayString = "${takeaway.messaging.delay-ms:2000}")
  public void tick() {
    if (!automatic) return;
    for (long shop : List.of(1L, 2L)) {
      try {
        publish(new OrderService.Actor("outbox-worker", shop, true), false);
        lastError = "";
      } catch (Exception failure) {
        lastError = failure.getClass().getSimpleName();
      }
    }
  }

  public synchronized Map<String, Object> publish(
      OrderService.Actor actor, boolean losePublisherAck) {
    return publishRoute(actor, losePublisherAck, "order.event");
  }

  synchronized Map<String, Object> publishRoute(
      OrderService.Actor actor, boolean losePublisherAck, String routingKey) {
    if (!actor.manager()) throw new OrderService.Problem("manager_required", 403);
    int confirmed = 0;
    var pending =
        d.orders.outbox(actor).stream()
            .filter(row -> !row.get("STATUS").equals("SENT"))
            .limit(100)
            .toList();
    for (var row : pending) {
      String bid = (String) row.get("ID"),
          eid = (String) row.get("EVENT_ID"),
          payload = (String) row.get("PAYLOAD");
      String outcome =
          d.tx.execute(
              status -> {
                var locked = d.one("SELECT status FROM outbox WHERE id=? FOR UPDATE", bid);
                if (locked.get("status").equals("SENT")) return "already_sent";
                d.db.update("UPDATE outbox SET attempts=attempts+1 WHERE id=?", bid);
                try {
                  var properties = new MessageProperties();
                  properties.setContentType("application/json");
                  properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
                  properties.setMessageId(eid);
                  var correlation = new CorrelationData(UUID.randomUUID().toString());
                  broker.send(
                      namespace + ".events",
                      routingKey,
                      new Message(payload.getBytes(StandardCharsets.UTF_8), properties),
                      correlation);
                  var confirmation = correlation.getFuture().get(4, TimeUnit.SECONDS);
                  if (!confirmation.isAck() || correlation.getReturned() != null)
                    return "broker_nack_or_unroutable";
                  if (losePublisherAck) return "injected_confirm_lost_after_broker_acceptance";
                  d.db.update("UPDATE outbox SET status='SENT' WHERE id=?", bid);
                  return "confirmed";
                } catch (Exception failure) {
                  return "broker_publish_unconfirmed";
                }
              });
      if (outcome.equals("confirmed")) confirmed++;
      else if (!outcome.equals("already_sent")) throw new OrderService.Problem(outcome, 503);
    }
    return Map.of(
        "publisher_confirmed",
        confirmed,
        "consumer_mode",
        "rabbitmq_manual_ack",
        "delivery_guarantee",
        "at_least_once_idempotent_database_effect");
  }

  public void receive(Message message, Channel channel) throws Exception {
    deliveries.incrementAndGet();
    long tag = message.getMessageProperties().getDeliveryTag();
    try {
      if (failBeforeCommitAttempts.getAndUpdate(value -> Math.max(0, value - 1)) > 0)
        throw new IllegalStateException("injected_database_unavailable");
      String payload = new String(message.getBody(), StandardCharsets.UTF_8);
      if (payload.length() > 16000) throw new IllegalArgumentException("oversized_event");
      Map<String, Object> event;
      try {
        event = d.orders.decode(payload);
      } catch (IllegalStateException malformed) {
        throw new IllegalArgumentException("malformed_event_json");
      }
      String eid = String.valueOf(event.get("event_id")),
          oid = String.valueOf(event.get("order_id")),
          kind = String.valueOf(event.get("kind"));
      d.tx.execute(
          status -> {
            // Serialize concurrent redeliveries on the immutable outbox row. Receipt + projection
            // commit together.
            var original = d.one("SELECT payload FROM outbox WHERE event_id=? FOR UPDATE", eid);
            if (!payload.equals(original.get("payload")))
              throw new IllegalArgumentException("event_payload_mismatch");
            if (d.db.queryForObject(
                    "SELECT COUNT(*) FROM consumer_receipts WHERE event_id=?", Integer.class, eid)
                == 0) {
              long shop =
                  d.db.queryForObject("SELECT shop_id FROM orders WHERE id=?", Long.class, oid);
              d.db.update(
                  "INSERT INTO consumer_receipts VALUES(?,?,?)", eid, payload, d.orders.now());
              d.db.update(
                  "INSERT INTO delivery_notifications VALUES(?,?,?,?,?)",
                  eid,
                  oid,
                  shop,
                  kind,
                  d.orders.now());
            }
            return null;
          });
      if (loseConsumerAckOnce.compareAndSet(true, false)) {
        // Fault injection exercises actual AMQP redelivery after an already-committed DB effect.
        channel.basicNack(tag, false, true);
        return;
      }
      channel.basicAck(tag, false);
    } catch (IllegalArgumentException | OrderService.Problem invalid) {
      channel.basicReject(tag, false); // Invalid messages go to the durable dead-letter queue.
    } catch (Exception transientFailure) {
      lastError = transientFailure.getClass().getSimpleName();
      Thread.sleep(250);
      // RabbitMQ >=4.3 counts basic.reject(true), not basic.nack, toward quorum delivery-limit.
      channel.basicReject(tag, true);
    }
  }

  public Map<String, Object> status(long shop) {
    return Map.of(
        "mode",
        "rabbitmq",
        "namespace",
        namespace,
        "deliveries_since_start",
        deliveries.get(),
        "last_error",
        lastError,
        "notifications",
        d.rows(
            "SELECT * FROM delivery_notifications WHERE shop_id=? ORDER BY created_at DESC LIMIT"
                + " 30",
            shop),
        "pending_outbox",
        d.db.queryForObject(
            "SELECT COUNT(*) FROM outbox b JOIN order_events e ON e.id=b.event_id JOIN orders o ON"
                + " o.id=e.order_id WHERE o.shop_id=? AND b.status<>'SENT'",
            Long.class,
            shop));
  }
}
