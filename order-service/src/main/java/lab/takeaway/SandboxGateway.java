package lab.takeaway;

/** Only the Alipay sandbox implements this boundary. Offline tests replace it explicitly. */
public interface SandboxGateway {
  record Trade(String orderId, String tradeNo, long amountCents, String state) {}

  record Refund(String orderId, String requestId, long amountCents, boolean completed) {}

  boolean configured();

  String precreate(String orderId, long amountCents);

  String pageUrl(String orderId, long amountCents);

  Trade query(String orderId);

  Refund refund(String orderId, String requestId, long amountCents, String reason);

  Refund queryRefund(String orderId, String requestId);
}
