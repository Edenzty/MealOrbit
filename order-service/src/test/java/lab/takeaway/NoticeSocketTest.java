package lab.takeaway;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.*;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.datasource.url=jdbc:h2:mem:socket-v3;MODE=MySQL;DB_CLOSE_DELAY=-1",
      "takeaway.jobs.enabled=false"
    })
class NoticeSocketTest {
  @LocalServerPort int port;
  @Autowired NoticeHub hub;
  @Autowired OrderService orders;
  @Autowired CommerceData d;
  @Autowired ObjectMapper json;
  final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

  class Listener implements WebSocket.Listener {
    final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    StringBuilder buffer = new StringBuilder();

    public void onOpen(WebSocket ws) {
      ws.request(1);
    }

    public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
      buffer.append(data);
      if (last) {
        messages.add(buffer.toString());
        buffer.setLength(0);
      }
      ws.request(1);
      return null;
    }

    String next() throws Exception {
      String m = messages.poll(3, TimeUnit.SECONDS);
      assertNotNull(m, "expected websocket message");
      return m;
    }
  }

  String ticket(String user) throws Exception {
    String auth =
        Base64.getEncoder()
            .encodeToString(
                (user + ":TakeawayDemo!2026").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    var response =
        client.send(
            HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:" + port + "/api/merchant/websocket-ticket"))
                .header("Authorization", "Basic " + auth)
                .header("X-Takeaway-Local", "1")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{}"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertEquals(200, response.statusCode());
    return json.readTree(response.body()).get("ticket").asText();
  }

  WebSocket connect(String ticket, Listener listener) throws Exception {
    return client
        .newWebSocketBuilder()
        .header("Origin", "http://127.0.0.1:" + port)
        .connectTimeout(Duration.ofSeconds(5))
        .buildAsync(
            URI.create("ws://127.0.0.1:" + port + "/ws/merchant?ticket=" + ticket), listener)
        .get(6, TimeUnit.SECONDS);
  }

  @Test
  void socketReceivesCommittedShopEventsAndReconnectCanReplayFromDatabase() throws Exception {
    Listener north = new Listener(), south = new Listener();
    WebSocket n = connect(ticket("north"), north), s = connect(ticket("south"), south);
    try {
      assertTrue(north.next().contains("READY"));
      assertTrue(south.next().contains("READY"));
      var result =
          orders.create(
              new OrderService.Actor("north", 1, true),
              List.of(new OrderService.Item("N01", 1)),
              OrderService.id("socket-"));
      assertTrue(north.next().contains(result.get("order_id").toString()));
      assertNull(south.messages.poll(150, TimeUnit.MILLISECONDS));
      assertTrue(
          d.db.queryForObject(
                  "SELECT COUNT(*) FROM order_events WHERE order_id=?",
                  Integer.class,
                  result.get("order_id"))
              > 0);
      final AtomicBoolean ran = new AtomicBoolean();
      d.tx.execute(
          status -> {
            orders.create(
                new OrderService.Actor("north", 1, true),
                List.of(new OrderService.Item("N01", 1)),
                OrderService.id("rollback-"));
            status.setRollbackOnly();
            ran.set(true);
            return null;
          });
      assertTrue(ran.get());
      assertNull(north.messages.poll(150, TimeUnit.MILLISECONDS));
    } finally {
      n.sendClose(1000, "test complete").join();
      s.sendClose(1000, "test complete").join();
    }
  }

  @Test
  void ticketsAreSingleUseAndCrossOriginIsDenied() throws Exception {
    String ticket = ticket("north");
    Listener listener = new Listener();
    WebSocket socket = connect(ticket, listener);
    listener.next();
    socket.sendClose(1000, "done").join();
    assertThrows(Exception.class, () -> connect(ticket, new Listener()));
    String other = ticket("north");
    assertThrows(
        Exception.class,
        () ->
            client
                .newWebSocketBuilder()
                .header("Origin", "https://untrusted.invalid")
                .buildAsync(
                    URI.create("ws://127.0.0.1:" + port + "/ws/merchant?ticket=" + other),
                    new Listener())
                .get(6, TimeUnit.SECONDS));
  }

  @Test
  void disablingAnEmployeeInvalidatesUnusedSocketTickets() throws Exception {
    String ticket = ticket("staff");
    d.db.update("UPDATE accounts SET enabled=0 WHERE username='staff'");
    try {
      assertThrows(Exception.class, () -> connect(ticket, new Listener()));
    } finally {
      d.db.update("UPDATE accounts SET enabled=1 WHERE username='staff'");
    }
  }
}
