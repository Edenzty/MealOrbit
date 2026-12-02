package lab.takeaway;

import java.util.Map;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.*;
import org.springframework.web.socket.*;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.util.UriComponentsBuilder;

@Configuration
@EnableWebSocket
public class SocketConfig implements WebSocketConfigurer {
  private final NoticeHub hub;

  public SocketConfig(NoticeHub hub) {
    this.hub = hub;
  }

  @Override
  public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
    registry
        .addHandler(hub, "/ws/merchant")
        .addInterceptors(
            new HandshakeInterceptor() {
              public boolean beforeHandshake(
                  ServerHttpRequest request,
                  ServerHttpResponse response,
                  WebSocketHandler handler,
                  Map<String, Object> attributes) {
                var key =
                    UriComponentsBuilder.fromUri(request.getURI())
                        .build()
                        .getQueryParams()
                        .getFirst("ticket");
                var ticket = hub.consume(key);
                if (ticket == null) {
                  response.setStatusCode(org.springframework.http.HttpStatus.FORBIDDEN);
                  return false;
                }
                String origin = request.getHeaders().getOrigin();
                String expected =
                    request.getURI().getScheme() + "://" + request.getURI().getAuthority();
                if (origin != null && !origin.equals(expected)) {
                  response.setStatusCode(org.springframework.http.HttpStatus.FORBIDDEN);
                  return false;
                }
                attributes.put("shop", ticket.shop());
                attributes.put("username", ticket.username());
                return true;
              }

              public void afterHandshake(
                  ServerHttpRequest r,
                  ServerHttpResponse p,
                  WebSocketHandler h,
                  Exception failure) {}
            });
  }
}
