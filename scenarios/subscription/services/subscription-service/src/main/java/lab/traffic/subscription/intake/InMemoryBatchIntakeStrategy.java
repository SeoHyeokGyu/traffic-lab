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

  /** 백그라운드 플러시 가상 스레드를 시작한다. */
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

  /** 청약 접수를 메모리 큐에 적재하고 대기 건수 게이지를 갱신한다. */
  @Override
  public void accept(SubscriptionOrder order) {
    queue.offer(order);
    metrics.updatePendingCount(order.runId(), queue.size());
  }

  /** 후처리 시작 전 큐에 남은 모든 접수를 즉시 비워 DB 에 반영한다. */
  @Override
  public void awaitFlush(UUID runId) {
    drainAll();
    metrics.updatePendingCount(runId, 0L);
  }

  @Override
  public long pendingCount() {
    return queue.size();
  }

  /** 플러시 워커를 중단하고 큐를 비워 실험 상태를 초기화한다. */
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

  /** 배치 크기 또는 플러시 주기마다 큐에서 접수를 꺼내 일괄 저장한다. */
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
        Thread.currentThread().interrupt();
        break;
      }
    }
  }

  private void drainAll() {
    List<SubscriptionOrder> batch = new ArrayList<>(batchSize);
    while (queue.drainTo(batch, batchSize) > 0) {
      persistBatch(List.copyOf(batch));
      batch.clear();
    }
  }

  private void persistBatch(List<SubscriptionOrder> batch) {
    subscriptionRepository.saveBatch(batch);
    OffsetDateTime now = OffsetDateTime.now();
    for (SubscriptionOrder order : batch) {
      metrics.recordConfirmationLatency(order.runId(), Duration.between(order.receivedAt(), now));
    }
    metrics.updatePendingCount(batch.getFirst().runId(), queue.size());
  }
}
