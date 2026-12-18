package lab.traffic.subscription.intake;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** P1 전략: 브로커 없이 애플리케이션 메모리 큐에 모았다가 배치 INSERT 로 저장한다. */
@Component
@RequiredArgsConstructor
public class InMemoryBatchIntakeStrategy implements IntakeStrategy {

  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;

  private final BlockingQueue<SubscriptionOrder> queue = new LinkedBlockingQueue<>();
  private final AtomicBoolean running = new AtomicBoolean(false);
  private volatile UUID activeRunId;
  private volatile int batchSize = 100;
  private volatile long flushIntervalMillis = 100L;
  private volatile Thread worker;

  @Override
  public String strategyId() {
    return "in-memory-batch";
  }

  @Override
  public void start(ActiveRunContext context) {
    reset(context.getRunId());
    this.activeRunId = context.getRunId();
    this.batchSize = Math.max(1, context.getInMemoryBatchSize());
    this.flushIntervalMillis = Math.max(10L, context.getInMemoryFlushIntervalMillis());
    this.running.set(true);
    this.worker =
        Thread.ofVirtual().name("in-memory-intake-" + context.getRunId()).start(this::runFlushLoop);
  }

  @Override
  public void accept(SubscriptionOrder order) {
    queue.offer(order);
    metrics.updatePendingCount(order.runId(), queue.size());
  }

  @Override
  public void awaitFlush(UUID runId) {
    drainAll();
    metrics.updatePendingCount(runId, 0L);
  }

  @Override
  public long pendingCount() {
    return queue.size();
  }

  @Override
  public void reset(UUID runId) {
    running.set(false);
    Thread currentWorker = worker;
    if (currentWorker != null) {
      currentWorker.interrupt();
      try {
        currentWorker.join(2000L);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      worker = null;
    }
    queue.clear();
    if (runId != null) {
      metrics.updatePendingCount(runId, 0L);
    }
    activeRunId = null;
  }

  private void runFlushLoop() {
    while (running.get()) {
      try {
        SubscriptionOrder first =
            queue.poll(flushIntervalMillis, java.util.concurrent.TimeUnit.MILLISECONDS);
        if (first != null) {
          List<SubscriptionOrder> batch = new ArrayList<>(batchSize);
          batch.add(first);
          queue.drainTo(batch, batchSize - 1);
          persistBatch(batch);
        }
      } catch (InterruptedException e) {
        if (!running.get()) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    }
  }

  private void drainAll() {
    while (!queue.isEmpty()) {
      List<SubscriptionOrder> batch = new ArrayList<>(batchSize);
      queue.drainTo(batch, batchSize);
      if (!batch.isEmpty()) {
        persistBatch(batch);
      }
    }
  }

  private void persistBatch(List<SubscriptionOrder> batch) {
    subscriptionRepository.saveBatch(batch);
    OffsetDateTime now = OffsetDateTime.now();
    for (SubscriptionOrder order : batch) {
      metrics.recordConfirmationLatency(order.runId(), Duration.between(order.receivedAt(), now));
    }
    UUID runId = activeRunId;
    if (runId != null) {
      metrics.updatePendingCount(runId, queue.size());
    }
  }
}
