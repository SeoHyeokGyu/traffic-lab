package lab.traffic.subscription.intake;

import java.util.UUID;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** P1 전략: 브로커 없이 애플리케이션 메모리 큐에 모았다가 배치 INSERT 로 저장한다. */
@Component
@RequiredArgsConstructor
public class InMemoryBatchIntakeStrategy implements IntakeStrategy {

  private final SubscriptionRepository subscriptionRepository;

  @Override
  public String strategyId() {
    return "in-memory-batch";
  }

  // TODO: 인메모리 버퍼 큐 적재 및 배치 크기/주기 기반 flush 워커를 구현한다.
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
