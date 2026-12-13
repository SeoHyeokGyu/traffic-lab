package lab.traffic.subscription.intake;

import java.util.UUID;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.springframework.stereotype.Component;

/** 전략 A: PostgreSQL 직접 저장. */
@Component
public class DirectDbIntakeStrategy implements IntakeStrategy {

  private final SubscriptionRepository subscriptionRepository;

  public DirectDbIntakeStrategy(SubscriptionRepository subscriptionRepository) {
    this.subscriptionRepository = subscriptionRepository;
  }

  @Override
  public String strategyId() {
    return "direct-db";
  }

  // TODO: 단건 접수 검증 후 DB 에 바로 저장한다.
  @Override
  public void accept(SubscriptionOrder order) {
    subscriptionRepository.save(order);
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
