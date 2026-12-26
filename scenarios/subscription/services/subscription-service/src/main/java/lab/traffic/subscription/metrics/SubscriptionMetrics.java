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

  /** 요청 수신부터 DB 저장 완료까지 걸린 접수 확정 지연을 기록한다. */
  public void recordConfirmationLatency(UUID runId, Duration latency) {
    Timer.builder("subscription_confirmation_seconds")
        .description("Time from request receipt to DB persistence")
        .tag(RUN_ID_TAG, runId.toString())
        .publishPercentileHistogram()
        .register(meterRegistry)
        .record(latency.isNegative() ? Duration.ZERO : latency);
  }

  /** 청약 마감 시각 이후 수신되어 거절된 요청 수를 누적한다. */
  public void recordAfterDeadlineRejection(UUID runId) {
    Counter.builder("subscription_after_deadline_rejected_total")
        .description("Requests rejected after subscription deadline")
        .tag(RUN_ID_TAG, runId.toString())
        .register(meterRegistry)
        .increment();
  }

  /** 비동기 버퍼(Kafka/메모리/Redis Streams)에 대기 중인 미저장 건수를 갱신한다. */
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

  /** 마감 후 배정 배치 진행률(0.0 ~ 1.0)을 갱신한다. */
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

  /** 배정 배치 및 환불액 계산 총 소요 시간(ms)을 기록한다. */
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

  /** 배정 처리 완료 청약자 누적 건수를 증가시킨다. */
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
