package lab.traffic.subscription.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * 5.2 공모주 청약 시나리오 Prometheus 지표(/actuator/prometheus).
 *
 * <p>// TODO: run_id 레이블을 달아 확정 지연, 저장 대기 건수, 마감 후 거절 건수, 배정 진행률/처리량을 등록한다.
 */
@Component
public class SubscriptionMetrics {

  private final MeterRegistry meterRegistry;

  public SubscriptionMetrics(MeterRegistry meterRegistry) {
    this.meterRegistry = meterRegistry;
  }

  public void recordConfirmationLatency(UUID runId, Duration latency) {}

  public void recordAfterDeadlineRejection(UUID runId) {}

  public void updatePendingCount(UUID runId, long pendingCount) {}

  public void updateAllocationProgress(UUID runId, double progress) {}
}
