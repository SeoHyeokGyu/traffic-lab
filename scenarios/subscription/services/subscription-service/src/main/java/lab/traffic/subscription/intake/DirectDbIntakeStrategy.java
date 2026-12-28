package lab.traffic.subscription.intake;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** 전략 A: PostgreSQL 직접 저장 (기준선). */
@Component
public class DirectDbIntakeStrategy implements IntakeStrategy {

  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;
  private final Duration flushTimeout;
  private final AtomicLong inFlight = new AtomicLong();

  @Autowired
  public DirectDbIntakeStrategy(
      SubscriptionRepository subscriptionRepository, SubscriptionMetrics metrics) {
    this(subscriptionRepository, metrics, Duration.ofSeconds(60));
  }

  DirectDbIntakeStrategy(
      SubscriptionRepository subscriptionRepository,
      SubscriptionMetrics metrics,
      Duration flushTimeout) {
    this.subscriptionRepository = subscriptionRepository;
    this.metrics = metrics;
    this.flushTimeout = flushTimeout;
  }

  @Override
  public String strategyId() {
    return "direct-db";
  }

  @Override
  public void accept(SubscriptionOrder order) {
    inFlight.incrementAndGet();
    try {
      subscriptionRepository.save(order);
      metrics.recordConfirmationLatency(
          order.runId(), Duration.between(order.receivedAt(), OffsetDateTime.now()));
    } finally {
      inFlight.decrementAndGet();
    }
  }

  @Override
  public void awaitFlush(UUID runId) {
    long deadlineNanos = System.nanoTime() + flushTimeout.toNanos();
    while (inFlight.get() > 0 && System.nanoTime() < deadlineNanos) {
      try {
        Thread.sleep(20L);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
  }

  @Override
  public long pendingCount() {
    return inFlight.get();
  }

  @Override
  public void reset(UUID runId) {
    inFlight.set(0L);
  }
}
