package lab.traffic.subscription.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.OffsetDateTime;
import java.util.UUID;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.junit.jupiter.api.Test;

class DirectDbIntakeStrategyTest {

  @Test
  void savesOrderAndRecordsConfirmationLatency() {
    SubscriptionRepository repository = mock(SubscriptionRepository.class);
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    SubscriptionMetrics metrics = new SubscriptionMetrics(registry);
    DirectDbIntakeStrategy strategy = new DirectDbIntakeStrategy(repository, metrics);

    UUID runId = UUID.randomUUID();
    SubscriptionOrder order =
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-1", 10L, 100_000L, OffsetDateTime.now());

    strategy.accept(order);

    verify(repository).save(order);
    assertThat(strategy.pendingCount()).isZero();
    assertThat(registry.find("subscription_confirmation_seconds").timer()).isNotNull();
    assertThat(registry.find("subscription_confirmation_seconds").timer().count()).isEqualTo(1L);
  }
}
