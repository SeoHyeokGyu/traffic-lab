package lab.traffic.subscription.metrics;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SubscriptionMetricsTest {

  @Test
  void clampsNegativeLatencyAndIgnoresNonPositiveProcessedCount() {
    SimpleMeterRegistry registry = new SimpleMeterRegistry();
    SubscriptionMetrics metrics = new SubscriptionMetrics(registry);
    UUID runId = UUID.randomUUID();

    metrics.recordConfirmationLatency(runId, Duration.ofMillis(-5));
    assertThat(registry.find("subscription_confirmation_seconds").timer().count()).isEqualTo(1L);

    metrics.incrementAllocationProcessed(runId, 0);
    metrics.incrementAllocationProcessed(runId, 3);
    assertThat(registry.find("subscription_allocation_processed_total").counter().count())
        .isEqualTo(3.0);
  }
}
