package lab.takeaway;

import static org.junit.jupiter.api.Assertions.*;

import com.alipay.api.*;
import com.alipay.api.internal.util.AlipaySignature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** Actual official SDK HTTP+RSA2 against an in-process fixture, NOT Alipay platform acceptance. */
class AlipaySignatureTransportTest {
  String encoded(byte[] bytes) {
    return Base64.getEncoder().encodeToString(bytes);
  }

  void exchange(boolean tamper) throws Exception {
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    var app = generator.generateKeyPair();
    var platform = generator.generateKeyPair();
    var requestVerified = new AtomicBoolean();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    var json = new ObjectMapper();
    server.createContext(
        "/gateway.do",
        request -> {
          try {
            var params = new HashMap<String, String>();
            String query = request.getRequestURI().getRawQuery();
            String content =
                new String(request.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            for (String pair : ((query == null ? "" : query + "&") + content).split("&")) {
              var values = pair.split("=", 2);
              params.put(
                  URLDecoder.decode(values[0], StandardCharsets.UTF_8),
                  URLDecoder.decode(values.length > 1 ? values[1] : "", StandardCharsets.UTF_8));
            }
            requestVerified.set(
                AlipaySignature.rsaCheckV2(
                    params, encoded(app.getPublic().getEncoded()), "UTF-8", "RSA2"));
            String node =
                "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"ORD-signed-fixture\",\"trade_no\":\"sandbox-trade-12345\",\"trade_status\":\"TRADE_SUCCESS\",\"total_amount\":\"12.34\"}";
            String signature =
                AlipaySignature.rsaSign(
                    node, encoded(platform.getPrivate().getEncoded()), "UTF-8", "RSA2");
            if (tamper) node = node.replace("12.34", "99.99");
            byte[] body =
                ("{\"alipay_trade_query_response\":" + node + ",\"sign\":\"" + signature + "\"}")
                    .getBytes(StandardCharsets.UTF_8);
            request.getResponseHeaders().set("Content-Type", "application/json;charset=UTF-8");
            request.sendResponseHeaders(200, body.length);
            request.getResponseBody().write(body);
            request.close();
          } catch (Exception failure) {
            request.sendResponseHeaders(500, -1);
            request.close();
          }
        });
    server.start();
    try {
      var config = new AlipayConfig();
      config.setServerUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/gateway.do");
      config.setAppId("2026120100000001");
      config.setPrivateKey(encoded(app.getPrivate().getEncoded()));
      config.setAlipayPublicKey(encoded(platform.getPublic().getEncoded()));
      config.setFormat("json");
      config.setCharset("UTF-8");
      config.setSignType("RSA2");
      var sdk =
          new DefaultAlipayClient(config) {
            @Override
            public <T extends AlipayResponse> T execute(AlipayRequest<T> request)
                throws AlipayApiException {
              try {
                return super.execute(request);
              } catch (AlipayApiException failure) {
                System.err.println(
                    "Synthetic loopback fixture SDK rejection: " + failure.getMessage());
                throw failure;
              }
            }
          };
      var gateway =
          new AlipaySandboxGateway(new MockEnvironment(), json) {
            @Override
            AlipayClient client() {
              return sdk;
            }
          };
      if (tamper)
        assertThrows(OrderService.Problem.class, () -> gateway.query("ORD-signed-fixture"));
      else {
        var result = gateway.query("ORD-signed-fixture");
        assertEquals(1234, result.amountCents());
        assertEquals("TRADE_SUCCESS", result.state());
      }
      assertTrue(requestVerified.get(), "Actual SDK request must carry a valid RSA2 signature");
    } finally {
      server.stop(0);
    }
  }

  @Test
  void officialSdkSignsRequestAndChecksSignedFixtureResponse() throws Exception {
    exchange(false);
  }

  @Test
  void officialSdkRejectsAmountChangedAfterResponseSigning() throws Exception {
    exchange(true);
  }

  @Test
  void officialSdkBuildsSignedSandboxPageUrlWithoutNetwork() throws Exception {
    var generator = KeyPairGenerator.getInstance("RSA");
    generator.initialize(2048);
    var pair = generator.generateKeyPair();
    var config = new AlipayConfig();
    config.setServerUrl(AlipaySandboxGateway.GATEWAY);
    config.setAppId("2026120100000001");
    config.setPrivateKey(encoded(pair.getPrivate().getEncoded()));
    config.setAlipayPublicKey(encoded(pair.getPublic().getEncoded()));
    config.setFormat("json");
    config.setCharset("UTF-8");
    config.setSignType("RSA2");
    var sdk = new DefaultAlipayClient(config);
    var gateway =
        new AlipaySandboxGateway(new MockEnvironment(), new ObjectMapper()) {
          @Override
          AlipayClient client() {
            return sdk;
          }
        };
    String url = gateway.pageUrl("ORD-web-fixture", 123);
    assertTrue(url.startsWith(AlipaySandboxGateway.GATEWAY + "?"));
    var params = new HashMap<String, String>();
    for (String entry : URI.create(url).getRawQuery().split("&")) {
      var p = entry.split("=", 2);
      params.put(
          URLDecoder.decode(p[0], StandardCharsets.UTF_8),
          URLDecoder.decode(p[1], StandardCharsets.UTF_8));
    }
    assertEquals("alipay.trade.page.pay", params.get("method"));
    assertEquals(
        "1.23",
        new ObjectMapper().readTree(params.get("biz_content")).path("total_amount").asText());
    assertTrue(
        AlipaySignature.rsaCheckV2(
            params, encoded(pair.getPublic().getEncoded()), "UTF-8", "RSA2"));
  }
}
