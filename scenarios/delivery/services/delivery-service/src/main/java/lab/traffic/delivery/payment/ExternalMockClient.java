package lab.traffic.delivery.payment;

import java.net.ConnectException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import lab.traffic.delivery.domain.FailReason;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

/**
 * {@code external-mock} 호출(데이터 모델 §4.3). 결제 승인은 Toxiproxy({@code payment-base-url})를 지나고, 나머지
 * ({@code internal-base-url})은 바로 부른다(계약 문서 §2, 장애 조건 형식 §3).
 */
@Component
public class ExternalMockClient {

  private final RestClient paymentClient;
  private final RestClient internalClient;

  public ExternalMockClient(
      @Value("${delivery.external-mock.payment-base-url}") String paymentBaseUrl,
      @Value("${delivery.external-mock.internal-base-url}") String internalBaseUrl,
      @Value("${delivery.external-mock.payment-timeout-millis}") int paymentTimeoutMillis,
      @Value("${delivery.external-mock.internal-timeout-millis}") int internalTimeoutMillis) {
    this.paymentClient =
        RestClient.builder()
            .baseUrl(paymentBaseUrl)
            .requestFactory(timeoutFactory(paymentTimeoutMillis))
            .build();
    this.internalClient =
        RestClient.builder()
            .baseUrl(internalBaseUrl)
            .requestFactory(timeoutFactory(internalTimeoutMillis))
            .build();
  }

  private static ClientHttpRequestFactory timeoutFactory(int millis) {
    var factory = new SimpleClientHttpRequestFactory();
    factory.setConnectTimeout(Duration.ofMillis(millis));
    factory.setReadTimeout(Duration.ofMillis(millis));
    return factory;
  }

  /** 결제 API 승인 요청. Idempotency-Key 는 주문 ID 를 그대로 쓴다(§5.3 빈칸 점검 #15). "타임아웃만" 전략이라 재시도는 하지 않는다. */
  public PaymentOutcome approve(UUID orderId, int amount) {
    try {
      var response =
          paymentClient
              .post()
              .uri("/payments")
              .header("Idempotency-Key", orderId.toString())
              .contentType(MediaType.APPLICATION_JSON)
              .body(new ApproveRequest(orderId, amount))
              .retrieve()
              .toEntity(ApproveResponse.class);
      var body = response.getBody();
      return new PaymentOutcome.Approved(body == null ? null : body.paymentId());
    } catch (HttpServerErrorException.ServiceUnavailable e) {
      // 503 PAYMENT_UNAVAILABLE: 일시 장애, 승인되지 않은 것이 확실하다(데이터 모델 §4.2).
      return new PaymentOutcome.Rejected(FailReason.PAYMENT_ERROR);
    } catch (HttpClientErrorException.Conflict e) {
      // 409 PAYMENT_VOIDED: 확인 작업이 이 멱등키를 먼저 무효 처리했다. 승인되지 않은 것이 확실하다(데이터 모델 §4.2).
      return new PaymentOutcome.Rejected(FailReason.PAYMENT_VOIDED);
    } catch (ResourceAccessException e) {
      if (e.getCause() instanceof ConnectException) {
        // 연결 자체가 거절됐다. 요청이 서버에 닿지 않았으니 승인됐을 리 없다(DISCONNECT 로 프록시가 꺼져 있을 때).
        return new PaymentOutcome.Rejected(FailReason.CONNECTION_FAILED);
      }
      // 타임아웃이거나, 응답을 기다리는 도중 연결이 끊겼다(DISCONNECT 가 이미 맺힌 연결을 끊었을 때).
      // 어느 쪽이든 서버가 이미 승인을 처리했을 수 있어 승인 여부를 모른다(PaymentOutcome.Unknown 문서 참고).
      return new PaymentOutcome.Unknown();
    }
  }

  /** 무효 또는 취소(확인 작업 전용, §4.2 "확인 작업"). 승인됐었는지를 돌려준다. */
  public boolean voidPayment(UUID orderId) {
    var response =
        internalClient
            .post()
            .uri("/payments/{idempotencyKey}/void", orderId)
            .retrieve()
            .body(VoidResponse.class);
    return response != null && response.wasApproved();
  }

  public List<PaymentRecordView> listPayments(UUID runId) {
    var records =
        internalClient
            .get()
            .uri("/internal/runs/{runId}/payments", runId)
            .retrieve()
            .body(PaymentRecordView[].class);
    return records == null ? List.of() : List.of(records);
  }

  public void resetRun(UUID runId) {
    internalClient.delete().uri("/internal/runs/{runId}", runId).retrieve().toBodilessEntity();
  }

  public void applyFault(UUID runId, int errorRatePercent) {
    internalClient
        .put()
        .uri("/internal/fault")
        .contentType(MediaType.APPLICATION_JSON)
        .body(new FaultRequest(runId, errorRatePercent))
        .retrieve()
        .toBodilessEntity();
  }

  public void clearFault() {
    // 서버(PaymentController.clearFault)는 runId 도 바디도 받지 않는다 — "지금 실험" 하나에만 장애를 걸 수 있어서다.
    // DELETE+바디는 HttpURLConnection 구현에 따라 다르게 다뤄질 수 있어 바디 없이 보낸다.
    internalClient.method(HttpMethod.DELETE).uri("/internal/fault").retrieve().toBodilessEntity();
  }

  private record ApproveRequest(UUID orderId, int amount) {}

  private record ApproveResponse(UUID paymentId) {}

  private record VoidResponse(boolean wasApproved) {}

  private record FaultRequest(UUID runId, int errorRatePercent) {}
}
