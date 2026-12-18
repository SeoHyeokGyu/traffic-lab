package lab.traffic.subscription.intake;

import java.util.UUID;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.SubscriptionOrder;

/** 청약 접수 저장 전략 (비교 축 1: DB 직접 저장 vs Kafka / 메모리 / Redis Streams 비동기 저장). */
public interface IntakeStrategy {

  String strategyId();

  default void start(ActiveRunContext context) {}

  void accept(SubscriptionOrder order);

  void awaitFlush(UUID runId);

  long pendingCount();

  void reset(UUID runId);
}
