package lab.traffic.subscription.intake;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Kafka 토픽에서 청약 접수를 배치로 읽어 DB 에 멱등 저장하는 컨슈머. */
@Component
public class KafkaSubscriptionConsumer {

  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;
  private final Duration flushTimeout;
  private final AtomicLong inFlight = new AtomicLong();
  private final AtomicReference<UUID> activeRunId = new AtomicReference<>();

  @Autowired
  public KafkaSubscriptionConsumer(
      SubscriptionRepository subscriptionRepository, SubscriptionMetrics metrics) {
    this(subscriptionRepository, metrics, Duration.ofSeconds(60));
  }

  KafkaSubscriptionConsumer(
      SubscriptionRepository subscriptionRepository,
      SubscriptionMetrics metrics,
      Duration flushTimeout) {
    this.subscriptionRepository = subscriptionRepository;
    this.metrics = metrics;
    this.flushTimeout = flushTimeout;
  }

  /** 새 실험 시작 시 현재 활성 runId 를 등록하고 미저장 건수를 초기화한다. */
  void start(UUID runId) {
    activeRunId.set(runId);
    inFlight.set(0L);
    metrics.updatePendingCount(runId, 0L);
  }

  /** 브로커 발행 직후 미저장(in-flight) 건수를 증가시킨다. */
  void trackPublished(UUID runId) {
    long count = inFlight.incrementAndGet();
    metrics.updatePendingCount(runId, count);
  }

  /** 브로커 발행 실패 시 증가시켰던 미저장 건수를 되돌린다. */
  void rollbackPublished(UUID runId) {
    long count = inFlight.updateAndGet(current -> Math.max(0L, current - 1));
    metrics.updatePendingCount(runId, count);
  }

  /** Kafka 토픽에서 청약 접수를 배치로 읽어 DB 에 멱등 저장하고 확정 지연을 기록한다. */
  @KafkaListener(
      topics = KafkaTopicConfig.TOPIC_SUBSCRIPTION_ORDERS,
      groupId = "subscription-intake",
      batch = "true")
  public void onMessages(List<String> payloads) {
    UUID current = activeRunId.get();
    if (payloads == null || payloads.isEmpty() || current == null) {
      return;
    }
    List<SubscriptionOrder> orders = new ArrayList<>(payloads.size());
    for (String payload : payloads) {
      SubscriptionOrder order = MAPPER.readValue(payload, SubscriptionOrder.class);
      if (current.equals(order.runId())) {
        orders.add(order);
      }
    }
    if (orders.isEmpty()) {
      return;
    }
    subscriptionRepository.saveBatch(orders);

    OffsetDateTime now = OffsetDateTime.now();
    for (SubscriptionOrder order : orders) {
      metrics.recordConfirmationLatency(order.runId(), Duration.between(order.receivedAt(), now));
    }
    long remaining =
        inFlight.updateAndGet(currentCount -> Math.max(0L, currentCount - orders.size()));
    metrics.updatePendingCount(current, remaining);
  }

  /** 발행된 메시지가 모두 DB 에 저장될 때까지(최대 flushTimeout) 대기한다. */
  public void awaitFlush(UUID runId) {
    long deadlineNanos = System.nanoTime() + flushTimeout.toNanos();
    while (inFlight.get() > 0 && System.nanoTime() < deadlineNanos) {
      try {
        Thread.sleep(50L);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
    metrics.updatePendingCount(runId, inFlight.get());
  }

  public long pendingCount() {
    return inFlight.get();
  }

  public void reset(UUID runId) {
    activeRunId.updateAndGet(current -> Objects.equals(current, runId) ? null : current);
    inFlight.set(0L);
    if (runId != null) {
      metrics.updatePendingCount(runId, 0L);
    }
  }
}
