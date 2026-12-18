package lab.traffic.subscription.intake;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** 전략 A: PostgreSQL 직접 저장 (기준선). */
@Component
@RequiredArgsConstructor
public class DirectDbIntakeStrategy implements IntakeStrategy {

  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;

  @Override
  public String strategyId() {
    return "direct-db";
  }

  @Override
  public void accept(SubscriptionOrder order) {
    subscriptionRepository.save(order);
    metrics.recordConfirmationLatency(
        order.runId(), Duration.between(order.receivedAt(), OffsetDateTime.now()));
  }

  @Override
  public void awaitFlush(UUID runId) {}

  @Override
  public long pendingCount() {
    return 0L;
  }

  @Override
  public void reset(UUID runId) {}
}
