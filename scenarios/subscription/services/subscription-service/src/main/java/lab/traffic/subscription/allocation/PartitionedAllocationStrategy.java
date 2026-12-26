package lab.traffic.subscription.allocation;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.DoubleConsumer;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.AllocationRecord;
import lab.traffic.subscription.domain.AllocationSummary;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** P1: 청약자를 분할해 병렬 배치로 균등 배정·추첨·환불액 계산을 수행한다. */
@Component
@RequiredArgsConstructor
public class PartitionedAllocationStrategy implements AllocationStrategy {

  private static final int CHUNK_SIZE = 500;

  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;

  @Override
  public String strategyId() {
    return "partitioned-batch";
  }

  /** 청약자 목록을 지정된 파티션 수로 나누어 가상 스레드에서 병렬로 배정 결과를 저장한다. */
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

    // 배정 수량 계산(추첨 포함)은 전체 청약자 기준 결정론적으로 1회 수행하고, DB 저장을 파티션별로 병렬화한다.
    List<AllocationRecord> records =
        EqualAllocationCalculator.calculate(
            context.getRunId(), context.getTotalShares(), context.getSharePrice(), orders);

    int partitions = Math.max(1, Math.min(context.getAllocationPartitions(), records.size()));
    int partitionSize = (records.size() + partitions - 1) / partitions;
    AtomicLong processed = new AtomicLong();
    AtomicLong allocatedShares = new AtomicLong();
    AtomicLong refundAmount = new AtomicLong();

    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<?>> futures = new ArrayList<>(partitions);
      for (int start = 0; start < records.size(); start += partitionSize) {
        int end = Math.min(start + partitionSize, records.size());
        List<AllocationRecord> slice = records.subList(start, end);
        futures.add(
            executor.submit(
                () -> {
                  for (int i = 0; i < slice.size(); i += CHUNK_SIZE) {
                    int chunkEnd = Math.min(i + CHUNK_SIZE, slice.size());
                    List<AllocationRecord> chunk = slice.subList(i, chunkEnd);
                    subscriptionRepository.saveAllocationsBatch(chunk);
                    long chunkShares = 0L;
                    long chunkRefund = 0L;
                    for (AllocationRecord record : chunk) {
                      chunkShares += record.allocatedShares();
                      chunkRefund += record.refundAmount();
                    }
                    allocatedShares.addAndGet(chunkShares);
                    refundAmount.addAndGet(chunkRefund);
                    long done = processed.addAndGet(chunk.size());
                    metrics.incrementAllocationProcessed(context.getRunId(), chunk.size());
                    double progress = (double) done / records.size();
                    progressCallback.accept(progress);
                    metrics.updateAllocationProgress(context.getRunId(), progress);
                  }
                }));
      }
      for (Future<?> future : futures) {
        future.get();
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("분할 배정 배치가 중단되었습니다.", e);
    } catch (ExecutionException e) {
      throw new IllegalStateException("분할 배정 배치 실행 중 오류가 발생했습니다.", e.getCause());
    }

    long durationMillis = (System.nanoTime() - startNanos) / 1_000_000L;
    metrics.recordAllocationDuration(context.getRunId(), durationMillis);
    return new AllocationSummary(
        context.getRunId(), records.size(), allocatedShares.get(), refundAmount.get());
  }
}
