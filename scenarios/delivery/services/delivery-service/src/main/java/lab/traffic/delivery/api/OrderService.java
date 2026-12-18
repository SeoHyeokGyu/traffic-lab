package lab.traffic.delivery.api;

import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import lab.traffic.delivery.internal.RunState;
import lab.traffic.delivery.payment.ExternalMockClient;
import lab.traffic.delivery.payment.PaymentOutcome;
import lab.traffic.delivery.repository.OrderRepository;
import lab.traffic.delivery.repository.StoreRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 주문 생성(§5.3). 주문 저장 → 결제 호출 → 상태 갱신을 한 트랜잭션으로 묶어 결제 호출 동안 DB 커넥션을 쥔다 — 의도한 것이다. 공유 자원(DB 커넥션 풀)이
 * 없으면 "번진 범위"가 전략과 무관하게 0이 되기 때문이다(§5.3 번진 범위의 정의, §5.3 빈칸 점검 #8).
 */
@Service
public class OrderService {

  private final RunState runState;
  private final StoreRepository storeRepository;
  private final OrderRepository orderRepository;
  private final ExternalMockClient externalMockClient;

  OrderService(
      RunState runState,
      StoreRepository storeRepository,
      OrderRepository orderRepository,
      ExternalMockClient externalMockClient) {
    this.runState = runState;
    this.storeRepository = storeRepository;
    this.orderRepository = orderRepository;
    this.externalMockClient = externalMockClient;
  }

  @Transactional
  public OrderOutcome createOrder() {
    var run = runState.current().orElseThrow(() -> new IllegalStateException("준비된 실험이 없다"));
    var settings = run.settings();
    var random = ThreadLocalRandom.current();

    var orderId = UUID.randomUUID();
    var userId = "u-" + random.nextInt(1, 100_000);
    var storeId = storeRepository.randomStoreId(settings.storeCount());
    var amount = random.nextInt(settings.orderAmountMinWon(), settings.orderAmountMaxWon() + 1);
    var createdAt = OffsetDateTime.now();
    orderRepository.insertPending(orderId, run.runId(), userId, storeId, amount, createdAt);

    var outcome = externalMockClient.approve(orderId, amount);
    var finishedAt = OffsetDateTime.now();
    return switch (outcome) {
      case PaymentOutcome.Approved approved -> {
        orderRepository.markCompleted(orderId, approved.paymentId(), finishedAt);
        yield new OrderOutcome(orderId, OrderOutcome.Kind.COMPLETED, null);
      }
      case PaymentOutcome.Rejected rejected -> {
        orderRepository.markFailedImmediate(orderId, rejected.reason(), finishedAt);
        yield new OrderOutcome(orderId, OrderOutcome.Kind.PAYMENT_FAILED, "PAYMENT_FAILED");
      }
      case PaymentOutcome.Unknown ignored -> {
        orderRepository.markPaymentUnknown(orderId, finishedAt);
        yield new OrderOutcome(orderId, OrderOutcome.Kind.PAYMENT_TIMEOUT, "PAYMENT_TIMEOUT");
      }
    };
  }

  /** 주문 API 응답으로 바꾸는 결과(§5.3 대상 서비스 API). */
  public record OrderOutcome(UUID orderId, Kind kind, String code) {

    public enum Kind {
      COMPLETED,
      PAYMENT_FAILED,
      PAYMENT_TIMEOUT
    }
  }
}
