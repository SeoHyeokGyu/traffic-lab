package lab.traffic.subscription.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 5.2 공모주 청약 시나리오 Prometheus 지표(/actuator/prometheus).
 *
 * <p>모든 시나리오 지표에는 {@code run_id} 태그를 붙여 experiment-service 가 실행별로 시계열을 분리 수집할 수 있게 한다.
 */
@Component
@RequiredArgsConstructor
public class SubscriptionMetrics {

  private static final String RUN_ID_TAG = "run_id";

  private final MeterRegistry meterRegistry;
  private final Map<UUID, AtomicLong> pendingCounts = new ConcurrentHashMap<>();
  private final Map<UUID, AtomicReference<Double>> allocationProgresses = new ConcurrentHashMap<>();
  private final Map<UUID, AtomicLong> allocationDurations = new ConcurrentHashMap<>();

  public void recordConfirmationLatency(UUID runId, Duration latency) {
    Timer.builder("subscription_confirmation_seconds")
        .description("Time from request receipt to DB persistence")
        .tag(RUN_ID_TAG, runId.toString())
        .publishPercentileHistogram()
        .register(meterRegistry)
        .record(latency.isNegative() ? Duration.ZERO : latency);
  }

  public void recordAfterDeadlineRejection(UUID runId) {
    Counter.builder("subscription_after_deadline_rejected_total")
        .description("Requests rejected after subscription deadline")
        .tag(RUN_ID_TAG, runId.toString())
        .register(meterRegistry)
        .increment();
  }

  public void updatePendingCount(UUID runId, long pendingCount) {
    pendingCounts
        .computeIfAbsent(
            runId,
            id -> {
              AtomicLong holder = new AtomicLong(0L);
              Gauge.builder("subscription_pending_count", holder, AtomicLong::doubleValue)
                  .description("Buffered subscription orders not yet persisted")
                  .tag(RUN_ID_TAG, id.toString())
                  .register(meterRegistry);
              return holder;
            })
        .set(Math.max(0L, pendingCount));
  }

  public void updateAllocationProgress(UUID runId, double progress) {
    allocationProgresses
        .computeIfAbsent(
            runId,
            id -> {
              AtomicReference<Double> holder = new AtomicReference<>(0.0);
              Gauge.builder("subscription_allocation_progress", holder, AtomicReference::get)
                  .description("Ratio of allocated applicants")
                  .tag(RUN_ID_TAG, id.toString())
                  .register(meterRegistry);
              return holder;
            })
        .set(Math.clamp(progress, 0.0, 1.0));
  }

  public void recordAllocationDuration(UUID runId, long durationMillis) {
    allocationDurations
        .computeIfAbsent(
            runId,
            id -> {
              AtomicLong holder = new AtomicLong(0L);
              Gauge.builder(
                      "subscription_allocation_duration_millis", holder, AtomicLong::doubleValue)
                  .description("Allocation batch duration in milliseconds")
                  .tag(RUN_ID_TAG, id.toString())
                  .register(meterRegistry);
              return holder;
            })
        .set(Math.max(0L, durationMillis));
  }

  public void incrementAllocationProcessed(UUID runId, long count) {
    if (count <= 0) {
      return;
    }
    Counter.builder("subscription_allocation_processed_total")
        .description("Total allocated applicants processed")
        .tag(RUN_ID_TAG, runId.toString())
        .register(meterRegistry)
        .increment((double) count);
  }
}
