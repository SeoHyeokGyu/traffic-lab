package lab.traffic.subscription.intake;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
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

  void trackPublished(UUID runId) {
    long count = inFlight.incrementAndGet();
    metrics.updatePendingCount(runId, count);
  }

  void rollbackPublished(UUID runId) {
    long count = inFlight.updateAndGet(current -> Math.max(0L, current - 1));
    metrics.updatePendingCount(runId, count);
  }

  @KafkaListener(
      topics = KafkaTopicConfig.TOPIC_SUBSCRIPTION_ORDERS,
      groupId = "subscription-intake",
      batch = "true")
  public void onMessages(List<String> payloads) {
    if (payloads == null || payloads.isEmpty()) {
      return;
    }
    List<SubscriptionOrder> orders = new ArrayList<>(payloads.size());
    for (String payload : payloads) {
      orders.add(MAPPER.readValue(payload, SubscriptionOrder.class));
    }
    subscriptionRepository.saveBatch(orders);

    OffsetDateTime now = OffsetDateTime.now();
    for (SubscriptionOrder order : orders) {
      metrics.recordConfirmationLatency(order.runId(), Duration.between(order.receivedAt(), now));
    }
    long remaining = inFlight.updateAndGet(current -> Math.max(0L, current - orders.size()));
    metrics.updatePendingCount(orders.getFirst().runId(), remaining);
  }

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
    inFlight.set(0L);
    if (runId != null) {
      metrics.updatePendingCount(runId, 0L);
    }
  }
}
