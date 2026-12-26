package lab.traffic.subscription.allocation;

import java.util.List;
import java.util.function.DoubleConsumer;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.AllocationRecord;
import lab.traffic.subscription.domain.AllocationSummary;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** P0: 단일 배치로 균등 배정·runId 시드 추첨·환불액 계산을 수행한다. */
@Component
@RequiredArgsConstructor
public class SingleBatchAllocationStrategy implements AllocationStrategy {

  private static final int CHUNK_SIZE = 500;

  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;

  @Override
  public String strategyId() {
    return "single-batch";
  }

  /** 단건 배치로 전체 청약자의 균등 배정과 환불액을 계산한 뒤 500건씩 분할 저장한다. */
  @Override
  public AllocationSummary allocate(ActiveRunContext context, DoubleConsumer progressCallback) {
    long startNanos = System.nanoTime();
    List<SubscriptionOrder> orders = subscriptionRepository.findOrdersByRunId(context.getRunId());
    if (orders.isEmpty()) {
      progressCallback.accept(1.0);
      metrics.updateAllocationProgress(context.getRunId(), 1.0);
      metrics.recordAllocationDuration(context.getRunId(), 0L);
      return new AllocationSummary(context.getRunId(), 0L, 0L, 0L);
    }

    List<AllocationRecord> records =
        EqualAllocationCalculator.calculate(
            context.getRunId(), context.getTotalShares(), context.getSharePrice(), orders);

    // 대량 배정 결과를 한 트랜잭션에 몰지 않도록 CHUNK_SIZE 단위로 나누어 저장하고 진행률을 갱신한다.
    long processed = 0L;
    long allocatedShares = 0L;
    long refundAmount = 0L;
    for (int i = 0; i < records.size(); i += CHUNK_SIZE) {
      int end = Math.min(i + CHUNK_SIZE, records.size());
      List<AllocationRecord> chunk = records.subList(i, end);
      subscriptionRepository.saveAllocationsBatch(chunk);
      for (AllocationRecord record : chunk) {
        allocatedShares += record.allocatedShares();
        refundAmount += record.refundAmount();
      }
      processed += chunk.size();
      metrics.incrementAllocationProcessed(context.getRunId(), chunk.size());
      double progress = (double) processed / records.size();
      progressCallback.accept(progress);
      metrics.updateAllocationProgress(context.getRunId(), progress);
    }

    long durationMillis = (System.nanoTime() - startNanos) / 1_000_000L;
    metrics.recordAllocationDuration(context.getRunId(), durationMillis);
    return new AllocationSummary(context.getRunId(), records.size(), allocatedShares, refundAmount);
  }
}
