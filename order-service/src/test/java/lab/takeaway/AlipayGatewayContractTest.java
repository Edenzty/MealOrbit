package lab.takeaway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.alipay.api.*;
import com.alipay.api.request.*;
import com.alipay.api.response.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.env.MockEnvironment;

class AlipayGatewayContractTest {
  @Test
  void precreateUsesOfficialSdkWithServerAmountAndStableMerchantOrder() throws Exception {
    var client = mock(AlipayClient.class);
    var response = new AlipayTradePrecreateResponse();
    response.setCode("10000");
    response.setBody(
        "{\"alipay_trade_precreate_response\":{\"code\":\"10000\",\"out_trade_no\":\"ORD-fixture\",\"qr_code\":\"https://sandbox.example.invalid/fixture\"}}");
    when(client.execute(any(AlipayTradePrecreateRequest.class))).thenReturn(response);
    var gateway =
        new AlipaySandboxGateway(new MockEnvironment(), new ObjectMapper()) {
          @Override
          AlipayClient client() {
            return client;
          }
        };
    assertTrue(gateway.precreate("ORD-fixture", 1234).startsWith("https://"));
    var request = ArgumentCaptor.forClass(AlipayTradePrecreateRequest.class);
    verify(client).execute(request.capture());
    var body = new ObjectMapper().readTree(request.getValue().getBizContent());
    assertEquals("12.34", body.path("total_amount").asText());
    assertEquals("ORD-fixture", body.path("out_trade_no").asText());
    assertEquals("alipay.trade.precreate", request.getValue().getApiMethodName());
  }

  @Test
  void amountConversionIsExactAndGatewayCannotBecomeProduction() {
    assertEquals("0.01", AlipaySandboxGateway.money(1));
    assertEquals(1234, AlipaySandboxGateway.cents("12.34"));
    assertThrows(ArithmeticException.class, () -> AlipaySandboxGateway.cents("12.345"));
    assertEquals(
        "https://openapi-sandbox.dl.alipaydev.com/gateway.do", AlipaySandboxGateway.GATEWAY);
  }

  @Test
  void unconfiguredSdkRefusesToMakeNetworkRequest() {
    var gateway = new AlipaySandboxGateway(new MockEnvironment(), new ObjectMapper());
    assertFalse(gateway.configured());
    assertEquals(
        "alipay_sandbox_not_configured",
        assertThrows(OrderService.Problem.class, () -> gateway.precreate("ORD-fixture", 100)).code);
  }

  @Test
  void notYetOpenedCheckoutIsNotMistakenForAProviderPayment() throws Exception {
    var client = mock(AlipayClient.class);
    var response = new AlipayTradeQueryResponse();
    response.setCode("40004");
    response.setSubCode("ACQ.TRADE_NOT_EXIST");
    when(client.execute(any(AlipayTradeQueryRequest.class))).thenReturn(response);
    var gateway =
        new AlipaySandboxGateway(new MockEnvironment(), new ObjectMapper()) {
          @Override
          AlipayClient client() {
            return client;
          }
        };
    var trade = gateway.query("ORD-not-created");
    assertEquals("NOT_CREATED", trade.state());
    assertNull(trade.tradeNo());
    assertEquals(0, trade.amountCents());
  }
}
