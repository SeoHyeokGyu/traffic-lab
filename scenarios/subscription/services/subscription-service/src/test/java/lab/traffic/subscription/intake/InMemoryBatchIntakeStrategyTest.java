package lab.traffic.subscription.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class InMemoryBatchIntakeStrategyTest {

  @Test
  void buffersOrdersAndFlushesAllOnAwaitFlush() {
    SubscriptionRepository repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    InMemoryBatchIntakeStrategy strategy = new InMemoryBatchIntakeStrategy(repository, metrics);

    UUID runId = UUID.randomUUID();
    ActiveRunContext context =
        new ActiveRunContext(
            runId,
            "in-memory-batch",
            "single-batch",
            1_000,
            10,
            10_000,
            OffsetDateTime.now().plusSeconds(60),
            10,
            3,
            100,
            2,
            5_000,
            100,
            4);

    strategy.start(context);
    strategy.accept(
        new SubscriptionOrder(UUID.randomUUID(), runId, "u1", 5, 50_000, OffsetDateTime.now()));
    strategy.accept(
        new SubscriptionOrder(UUID.randomUUID(), runId, "u2", 5, 50_000, OffsetDateTime.now()));
    strategy.awaitFlush(runId);
    strategy.reset(runId);

    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<SubscriptionOrder>> captor = ArgumentCaptor.forClass(List.class);
    verify(repository, org.mockito.Mockito.atLeastOnce()).saveBatch(captor.capture());
    List<SubscriptionOrder> persisted = new ArrayList<>();
    captor.getAllValues().forEach(persisted::addAll);
    assertThat(persisted).hasSize(2);
    assertThat(strategy.pendingCount()).isZero();
  }
}
