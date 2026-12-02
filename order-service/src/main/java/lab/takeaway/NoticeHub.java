package lab.takeaway;

import static lab.takeaway.CommerceData.*;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;

@Component
public class NoticeHub extends TextWebSocketHandler {
  private static final String AUTHORIZED = "takeaway_authorized";
  private final org.springframework.jdbc.core.JdbcTemplate db;

  public NoticeHub(org.springframework.jdbc.core.JdbcTemplate db) {
    this.db = db;
  }

  record Ticket(String username, long shop, long expires) {}

  private final Map<String, Ticket> tickets = new ConcurrentHashMap<>();
  private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();

  public Map<String, Object> ticket(Authentication auth) {
    var user = account(auth);
    if (user.role().equals("CUSTOMER"))
      throw new OrderService.Problem("merchant_account_required", 403);
    long now = Instant.now().getEpochSecond();
    tickets.entrySet().removeIf(e -> e.getValue().expires() < now);
    if (tickets.size() > 500) throw new OrderService.Problem("ticket_capacity", 429);
    String key = UUID.randomUUID().toString() + UUID.randomUUID();
    tickets.put(key, new Ticket(user.username(), user.shopId(), now + 30));
    return Map.of("ticket", key, "expires_in", 30);
  }

  Ticket consume(String key) {
    if (key == null) return null;
    var ticket = tickets.remove(key);
    if (ticket == null || ticket.expires() < Instant.now().getEpochSecond()) return null;
    int active =
        db.queryForObject(
            "SELECT COUNT(*) FROM accounts WHERE username=? AND shop_id=? AND enabled=1 AND role IN"
                + " ('MANAGER','STAFF','VIEWER')",
            Integer.class,
            ticket.username(),
            ticket.shop());
    return active == 1 ? ticket : null;
  }

  @Override
  public void afterConnectionEstablished(WebSocketSession session) throws Exception {
    // Register before the final DB check so a concurrent disable can find and close us.
    // Broadcasts ignore the session until activation has actually completed.
    session.getAttributes().put(AUTHORIZED, false);
    sessions.put(session.getId(), session);
    try {
      int active =
          db.queryForObject(
              "SELECT COUNT(*) FROM accounts WHERE username=? AND shop_id=? AND enabled=1"
                  + " AND role IN ('MANAGER','STAFF','VIEWER')",
              Integer.class,
              session.getAttributes().get("username"),
              session.getAttributes().get("shop"));
      synchronized (session) {
        if (active != 1 || !session.isOpen()) {
          sessions.remove(session.getId());
          if (session.isOpen()) session.close(CloseStatus.POLICY_VIOLATION);
          return;
        }
        session.getAttributes().put(AUTHORIZED, true);
        session.sendMessage(new TextMessage("{\"kind\":\"READY\"}"));
      }
    } catch (Exception failure) {
      session.getAttributes().put(AUTHORIZED, false);
      sessions.remove(session.getId());
      try {
        session.close(CloseStatus.SERVER_ERROR);
      } catch (Exception ignored) {
      }
      throw failure;
    }
  }

  @Override
  public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
    session.getAttributes().put(AUTHORIZED, false);
    sessions.remove(session.getId());
  }

  public void broadcast(long shop, String payload) {
    for (var session : sessions.values())
      if (Boolean.TRUE.equals(session.getAttributes().get(AUTHORIZED))
          && Objects.equals(session.getAttributes().get("shop"), shop)
          && session.isOpen())
        try {
          synchronized (session) {
            if (Boolean.TRUE.equals(session.getAttributes().get(AUTHORIZED)) && session.isOpen())
              session.sendMessage(new TextMessage(payload));
          }
        } catch (Exception failure) {
          sessions.remove(session.getId());
          try {
            session.close();
          } catch (Exception ignored) {
          }
        }
  }

  public void disconnect(String username) {
    for (var session : sessions.values())
      if (Objects.equals(session.getAttributes().get("username"), username))
        try {
          synchronized (session) {
            session.getAttributes().put(AUTHORIZED, false);
            sessions.remove(session.getId());
            session.close(CloseStatus.POLICY_VIOLATION);
          }
        } catch (Exception ignored) {
        }
  }
}
