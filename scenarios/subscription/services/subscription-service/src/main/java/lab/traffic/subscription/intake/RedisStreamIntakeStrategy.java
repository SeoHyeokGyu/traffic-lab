package lab.traffic.subscription.intake;

import java.util.UUID;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** P1 전략: Redis Streams 에 적재 후 응답하고, 컨슈머가 배치로 DB 에 저장한다. */
@Component
@RequiredArgsConstructor
public class RedisStreamIntakeStrategy implements IntakeStrategy {

  private final SubscriptionRepository subscriptionRepository;

  @Override
  public String strategyId() {
    return "redis-stream";
  }

  // TODO: Redis Streams XADD 발행 및 컨슈머 그룹 배치 저장을 구현한다.
  @Override
  public void accept(SubscriptionOrder order) {}

  @Override
  public void awaitFlush(UUID runId) {}

  @Override
  public long pendingCount() {
    return 0L;
  }

  @Override
  public void reset(UUID runId) {}
}
