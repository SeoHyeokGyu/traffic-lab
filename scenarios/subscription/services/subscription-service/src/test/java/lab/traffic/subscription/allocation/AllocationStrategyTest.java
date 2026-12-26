package lab.traffic.subscription.allocation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.AllocationRecord;
import lab.traffic.subscription.domain.AllocationSummary;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

class AllocationStrategyTest {

  private interface StrategyFactory {
    AllocationStrategy create(SubscriptionRepository repo, SubscriptionMetrics metrics);
  }

  static Stream<StrategyFactory> strategies() {
    return Stream.of(SingleBatchAllocationStrategy::new, PartitionedAllocationStrategy::new);
  }

  @ParameterizedTest
  @MethodSource("strategies")
  void handlesEmptyOrdersAndReportsFullProgress(StrategyFactory factory) {
    SubscriptionRepository repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    AllocationStrategy strategy = factory.create(repository, metrics);

    UUID runId = UUID.randomUUID();
    when(repository.findOrdersByRunId(runId)).thenReturn(List.of());
    List<Double> progressUpdates = new ArrayList<>();

    AllocationSummary summary = strategy.allocate(context(runId, 1000L), progressUpdates::add);

    verify(repository, never()).saveAllocationsBatch(anyList());
    assertThat(summary.totalApplicants()).isZero();
    assertThat(summary.totalAllocatedShares()).isZero();
    assertThat(summary.totalRefundAmount()).isZero();
    assertThat(progressUpdates).containsExactly(1.0);
  }

  @ParameterizedTest
  @MethodSource("strategies")
  void chunksLargeOrderSetAndComputesExactTotals(StrategyFactory factory) {
    SubscriptionRepository repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    AllocationStrategy strategy = factory.create(repository, metrics);

    UUID runId = UUID.randomUUID();
    long sharePrice = 10_000L;
    long totalShares = 3_000L;
    OffsetDateTime now = OffsetDateTime.now();
    List<SubscriptionOrder> orders =
        IntStream.range(0, 1_200)
            .mapToObj(
                i ->
                    new SubscriptionOrder(
                        UUID.nameUUIDFromBytes(("order-" + i).getBytes()),
                        runId,
                        "user-" + i,
                        10L,
                        10L * sharePrice,
                        now))
            .toList();
    when(repository.findOrdersByRunId(runId)).thenReturn(orders);

    List<Double> progressUpdates = Collections.synchronizedList(new ArrayList<>());
    AllocationSummary summary =
        strategy.allocate(context(runId, totalShares), progressUpdates::add);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<AllocationRecord>> captor = ArgumentCaptor.forClass(List.class);
    verify(repository, atLeast(3)).saveAllocationsBatch(captor.capture());

    List<AllocationRecord> saved = new ArrayList<>();
    captor.getAllValues().forEach(saved::addAll);

    assertThat(saved).hasSize(1_200);
    assertThat(summary.totalApplicants()).isEqualTo(1_200L);
    assertThat(summary.totalAllocatedShares()).isEqualTo(totalShares);
    assertThat(saved.stream().mapToLong(AllocationRecord::allocatedShares).sum())
        .isEqualTo(totalShares);
    assertThat(saved)
        .allSatisfy(
            r ->
                assertThat(r.refundAmount())
                    .isEqualTo(r.depositAmount() - r.allocatedShares() * sharePrice));
    assertThat(progressUpdates).isNotEmpty();
    assertThat(progressUpdates.stream().mapToDouble(Double::doubleValue).max().orElse(0.0))
        .isEqualTo(1.0);
  }

  private static ActiveRunContext context(UUID runId, long totalShares) {
    return new ActiveRunContext(
        runId,
        "direct-db",
        "single-batch",
        totalShares,
        100L,
        10_000L,
        OffsetDateTime.now().plusSeconds(60),
        10L,
        3,
        100,
        100,
        100L,
        100,
        4);
  }
}
