package lab.takeaway;

import com.alipay.api.*;
import com.alipay.api.request.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class AlipaySandboxGateway implements SandboxGateway {
  public static final String GATEWAY = "https://openapi-sandbox.dl.alipaydev.com/gateway.do";
  final Environment env;
  final ObjectMapper json;

  public AlipaySandboxGateway(Environment env, ObjectMapper json) {
    this.env = env;
    this.json = json;
  }

  String credential(String name) {
    String value = env.getProperty(name);
    if (value != null && !value.isBlank()) return normalize(name, value);
    String file = env.getProperty(name + "_FILE");
    if (file == null || file.isBlank()) return null;
    try {
      return normalize(name, java.nio.file.Files.readString(java.nio.file.Path.of(file)));
    } catch (java.io.IOException failure) {
      throw new OrderService.Problem("sandbox_credential_file_unreadable", 503);
    }
  }

  String normalize(String name, String value) {
    return name.equals("ALIPAY_APP_ID")
        ? value.trim()
        : value
            .replaceAll("-----BEGIN [A-Z ]+-----|-----END [A-Z ]+-----", "")
            .replaceAll("\\s", "");
  }

  @Override
  public boolean configured() {
    return List.of("ALIPAY_APP_ID", "ALIPAY_PRIVATE_KEY", "ALIPAY_PUBLIC_KEY").stream()
        .allMatch(name -> credential(name) != null && !credential(name).isBlank());
  }

  AlipayClient client() throws AlipayApiException {
    if (!configured()) throw new OrderService.Problem("alipay_sandbox_not_configured", 503);
    var config = new AlipayConfig();
    config.setServerUrl(GATEWAY); // Deliberately cannot be switched to the production gateway.
    config.setAppId(env.getProperty("ALIPAY_APP_ID"));
    config.setPrivateKey(credential("ALIPAY_PRIVATE_KEY"));
    config.setAlipayPublicKey(credential("ALIPAY_PUBLIC_KEY"));
    config.setFormat("json");
    config.setCharset("UTF-8");
    config.setSignType("RSA2");
    config.setConnectTimeout(3000);
    config.setReadTimeout(10000);
    return new DefaultAlipayClient(config);
  }

  static String money(long cents) {
    if (cents <= 0) throw new IllegalArgumentException("positive_cents_required");
    return BigDecimal.valueOf(cents, 2).toPlainString();
  }

  static long cents(Object amount) {
    return new BigDecimal(String.valueOf(amount)).movePointRight(2).longValueExact();
  }

  String biz(Map<String, Object> body) {
    try {
      return json.writeValueAsString(body);
    } catch (Exception impossible) {
      throw new IllegalArgumentException("invalid_payment_payload");
    }
  }

  Map<String, Object> body(AlipayResponse response, String node) {
    try {
      // DefaultAlipayClient verifies the signed response using the configured Alipay public key.
      var value = json.readTree(response.getBody()).path(node);
      if (!response.isSuccess() || !value.path("code").asText().equals("10000"))
        throw new OrderService.Problem("sandbox_provider_rejected", 502);
      return json.convertValue(
          value, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {});
    } catch (OrderService.Problem failure) {
      throw failure;
    } catch (Exception failure) {
      throw new OrderService.Problem("sandbox_invalid_response", 502);
    }
  }

  @Override
  public String precreate(String orderId, long amount) {
    try {
      var request = new AlipayTradePrecreateRequest();
      request.setBizContent(
          biz(
              Map.of(
                  "out_trade_no",
                  orderId,
                  "total_amount",
                  money(amount),
                  "subject",
                  "饭点引力沙箱订单 " + orderId,
                  "timeout_express",
                  "15m")));
      var response = body(client().execute(request), "alipay_trade_precreate_response");
      if (!orderId.equals(response.get("out_trade_no")))
        throw new OrderService.Problem("sandbox_order_mismatch", 502);
      String qr = String.valueOf(response.get("qr_code"));
      if (!qr.startsWith("https://")) throw new OrderService.Problem("sandbox_qr_invalid", 502);
      return qr;
    } catch (AlipayApiException failure) {
      throw new OrderService.Problem("sandbox_request_unknown", 504);
    }
  }

  @Override
  public Trade query(String orderId) {
    try {
      var request = new AlipayTradeQueryRequest();
      request.setBizContent(biz(Map.of("out_trade_no", orderId)));
      var raw = client().execute(request);
      if ("ACQ.TRADE_NOT_EXIST".equals(raw.getSubCode()))
        return new Trade(orderId, null, 0, "NOT_CREATED");
      var response = body(raw, "alipay_trade_query_response");
      return new Trade(
          String.valueOf(response.get("out_trade_no")),
          String.valueOf(response.get("trade_no")),
          cents(response.get("total_amount")),
          String.valueOf(response.get("trade_status")));
    } catch (AlipayApiException failure) {
      throw new OrderService.Problem("sandbox_query_unknown", 504);
    }
  }

  @Override
  public String pageUrl(String orderId, long amount) {
    try {
      var request = new AlipayTradePagePayRequest();
      request.setBizContent(
          biz(
              Map.of(
                  "out_trade_no",
                  orderId,
                  "total_amount",
                  money(amount),
                  "subject",
                  "饭点引力沙箱订单 " + orderId,
                  "product_code",
                  "FAST_INSTANT_TRADE_PAY",
                  "timeout_express",
                  "15m")));
      String url = client().pageExecute(request, "GET").getBody();
      if (!url.startsWith(GATEWAY + "?"))
        throw new OrderService.Problem("sandbox_page_url_invalid", 502);
      return url;
    } catch (AlipayApiException failure) {
      throw new OrderService.Problem("sandbox_page_signing_failed", 502);
    }
  }

  @Override
  public Refund refund(String orderId, String requestId, long amount, String reason) {
    try {
      var request = new AlipayTradeRefundRequest();
      request.setBizContent(
          biz(
              Map.of(
                  "out_trade_no",
                  orderId,
                  "out_request_no",
                  requestId,
                  "refund_amount",
                  money(amount),
                  "refund_reason",
                  reason)));
      var response = body(client().execute(request), "alipay_trade_refund_response");
      return new Refund(
          String.valueOf(response.get("out_trade_no")),
          requestId,
          cents(response.get("refund_fee")),
          true);
    } catch (AlipayApiException failure) {
      throw new OrderService.Problem("sandbox_refund_unknown", 504);
    }
  }

  @Override
  public Refund queryRefund(String orderId, String requestId) {
    try {
      var request = new AlipayTradeFastpayRefundQueryRequest();
      request.setBizContent(biz(Map.of("out_trade_no", orderId, "out_request_no", requestId)));
      var response = body(client().execute(request), "alipay_trade_fastpay_refund_query_response");
      return new Refund(
          String.valueOf(response.get("out_trade_no")),
          String.valueOf(response.get("out_request_no")),
          cents(response.get("refund_amount")),
          "REFUND_SUCCESS".equals(response.get("refund_status")));
    } catch (AlipayApiException failure) {
      throw new OrderService.Problem("sandbox_refund_query_unknown", 504);
    }
  }
}
