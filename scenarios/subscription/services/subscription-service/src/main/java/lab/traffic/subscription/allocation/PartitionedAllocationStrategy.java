package lab.traffic.subscription.allocation;

import java.util.function.DoubleConsumer;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.AllocationSummary;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.springframework.stereotype.Component;

/** P1: 청약자를 분할해 병렬 배치로 균등 배정·추첨·환불액 계산을 수행한다. */
@Component
public class PartitionedAllocationStrategy implements AllocationStrategy {

  private final SubscriptionRepository subscriptionRepository;

  public PartitionedAllocationStrategy(SubscriptionRepository subscriptionRepository) {
    this.subscriptionRepository = subscriptionRepository;
  }

  @Override
  public String strategyId() {
    return "partitioned-batch";
  }

  // TODO: 분할 병렬 배정 배치를 구현한다.
  @Override
  public AllocationSummary allocate(ActiveRunContext context, DoubleConsumer progressCallback) {
    progressCallback.accept(1.0);
    return new AllocationSummary(context.runId(), 0L, 0L, 0L);
  }
}
