package lab.takeaway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.Map;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.socket.*;

class NoticeAuthorizationTest {
  WebSocketSession session() {
    var s = mock(WebSocketSession.class);
    when(s.getId()).thenReturn("activation-test");
    when(s.isOpen()).thenReturn(true);
    when(s.getAttributes())
        .thenReturn(new ConcurrentHashMap<>(Map.of("username", "staff", "shop", 1L)));
    return s;
  }

  @Test
  void disabledBetweenHandshakeAndActivationCannotReceiveReadyOrEvents() throws Exception {
    var db = mock(JdbcTemplate.class);
    when(db.queryForObject(anyString(), eq(Integer.class), any(), any())).thenReturn(0);
    var hub = new NoticeHub(db);
    var s = session();
    // Handshake may have passed before the disable transaction committed.
    hub.afterConnectionEstablished(s);
    hub.broadcast(1L, "sensitive-order");
    verify(s).close(CloseStatus.POLICY_VIOLATION);
    verify(s, never()).sendMessage(any());
  }

  @Test
  void broadcastsWaitUntilDatabaseAuthorizationHasCompleted() throws Exception {
    var entered = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    var db = mock(JdbcTemplate.class);
    when(db.queryForObject(anyString(), eq(Integer.class), any(), any()))
        .thenAnswer(
            invocation -> {
              entered.countDown();
              assertTrue(release.await(3, TimeUnit.SECONDS));
              return 1;
            });
    var hub = new NoticeHub(db);
    var s = session();
    var pool = Executors.newSingleThreadExecutor();
    try {
      var activation =
          pool.submit(
              () -> {
                hub.afterConnectionEstablished(s);
                return null;
              });
      assertTrue(entered.await(2, TimeUnit.SECONDS));
      hub.broadcast(1L, "must-not-arrive-before-ready");
      verify(s, never()).sendMessage(any());
      release.countDown();
      activation.get(3, TimeUnit.SECONDS);
      verify(s, times(1)).sendMessage(any());
      hub.broadcast(1L, "committed-order");
      verify(s, times(2)).sendMessage(any());
    } finally {
      release.countDown();
      pool.shutdownNow();
    }
  }
}
