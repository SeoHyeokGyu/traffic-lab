package lab.traffic.delivery.api;

import java.time.OffsetDateTime;
import lab.traffic.delivery.domain.FailReason;
import lab.traffic.delivery.internal.RunState;
import lab.traffic.delivery.payment.ExternalMockClient;
import lab.traffic.delivery.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 늦게 도착한 승인 처리(데이터 모델 §4.2 "확인 작업"). {@code PAYMENT_UNKNOWN} 주문을 1초마다 무효 요청으로 확인해 승인 됐으면 취소, 아니면
 * 무효로 기록하고 실패로 끝낸다. 장애가 걸린 동안은 확인 호출도 실패하므로 재시도 횟수만 늘리고 다음 주기에 다시 한다.
 */
@Component
public class ReconciliationJob {

  private static final Logger log = LoggerFactory.getLogger(ReconciliationJob.class);

  private final RunState runState;
  private final OrderRepository orderRepository;
  private final ExternalMockClient externalMockClient;

  ReconciliationJob(
      RunState runState, OrderRepository orderRepository, ExternalMockClient externalMockClient) {
    this.runState = runState;
    this.orderRepository = orderRepository;
    this.externalMockClient = externalMockClient;
  }

  @Scheduled(fixedDelayString = "${delivery.reconcile.interval-millis:1000}")
  public void reconcile() {
    runState
        .current()
        .ifPresent(
            run -> {
              for (var orderId : orderRepository.findPaymentUnknownOrderIds(run.runId())) {
                try {
                  var wasApproved = externalMockClient.voidPayment(orderId);
                  var now = OffsetDateTime.now();
                  var reason =
                      wasApproved ? FailReason.LATE_APPROVAL_CANCELLED : FailReason.PAYMENT_TIMEOUT;
                  orderRepository.markReconciledFailed(orderId, reason, now);
                } catch (Exception e) {
                  // 장애가 아직 걸려 있음. 다음 주기에 다시 한다.
                  log.debug("확인 작업 호출 실패, 다음 주기에 다시 한다: orderId={}", orderId, e);
                  orderRepository.incrementReconcileAttempt(orderId);
                }
              }
            });
  }
}
