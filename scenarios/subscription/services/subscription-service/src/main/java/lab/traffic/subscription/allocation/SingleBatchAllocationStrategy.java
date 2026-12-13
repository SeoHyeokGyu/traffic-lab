package lab.traffic.subscription.allocation;

import java.util.function.DoubleConsumer;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.AllocationSummary;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.springframework.stereotype.Component;

/** P0: 단일 배치로 균등 배정·runId 시드 추첨·환불액 계산을 수행한다. */
@Component
public class SingleBatchAllocationStrategy implements AllocationStrategy {

  private final SubscriptionRepository subscriptionRepository;

  public SingleBatchAllocationStrategy(SubscriptionRepository subscriptionRepository) {
    this.subscriptionRepository = subscriptionRepository;
  }

  @Override
  public String strategyId() {
    return "single-batch";
  }

  // TODO: 단일 배치 균등 배정 및 환불액 계산을 구현한다.
  @Override
  public AllocationSummary allocate(ActiveRunContext context, DoubleConsumer progressCallback) {
    progressCallback.accept(1.0);
    return new AllocationSummary(context.runId(), 0L, 0L, 0L);
  }
}
