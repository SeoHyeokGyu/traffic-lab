package lab.traffic.subscription.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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

  @Test
  void awaitsInFlightSaveUntilCompleted() throws InterruptedException {
    SubscriptionRepository repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    DirectDbIntakeStrategy strategy = new DirectDbIntakeStrategy(repository, metrics);

    CountDownLatch saveStarted = new CountDownLatch(1);
    CountDownLatch releaseSave = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              saveStarted.countDown();
              releaseSave.await(5, TimeUnit.SECONDS);
              return null;
            })
        .when(repository)
        .save(any());

    UUID runId = UUID.randomUUID();
    SubscriptionOrder order =
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-2", 10L, 100_000L, OffsetDateTime.now());

    Thread acceptThread = Thread.ofVirtual().start(() -> strategy.accept(order));
    assertThat(saveStarted.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(strategy.pendingCount()).isEqualTo(1L);

    CountDownLatch flushFinished = new CountDownLatch(1);
    Thread flushThread =
        Thread.ofVirtual()
            .start(() -> {
              strategy.awaitFlush(runId);
              flushFinished.countDown();
            });

    assertThat(flushFinished.await(100, TimeUnit.MILLISECONDS)).isFalse();

    releaseSave.countDown();
    acceptThread.join(5000);
    flushThread.join(5000);

    assertThat(flushFinished.getCount()).isZero();
    assertThat(strategy.pendingCount()).isZero();
  }

  @Test
  void releasesInFlightCountWhenSaveFails() {
    SubscriptionRepository repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    DirectDbIntakeStrategy strategy = new DirectDbIntakeStrategy(repository, metrics);

    doThrow(new RuntimeException("db failure")).when(repository).save(any());

    UUID runId = UUID.randomUUID();
    SubscriptionOrder order =
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-3", 10L, 100_000L, OffsetDateTime.now());

    assertThatThrownBy(() -> strategy.accept(order)).isInstanceOf(RuntimeException.class);
    assertThat(strategy.pendingCount()).isZero();
  }

  @Test
  void awaitFlushReturnsImmediatelyWhenNoInFlightOrders() {
    SubscriptionRepository repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    DirectDbIntakeStrategy strategy = new DirectDbIntakeStrategy(repository, metrics);

    UUID runId = UUID.randomUUID();
    strategy.awaitFlush(runId);

    assertThat(strategy.pendingCount()).isZero();
  }

  @Test
  void awaitFlushStopsWhenTimeoutExpires() throws InterruptedException {
    SubscriptionRepository repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    DirectDbIntakeStrategy strategy =
        new DirectDbIntakeStrategy(repository, metrics, Duration.ofMillis(50));

    CountDownLatch saveStarted = new CountDownLatch(1);
    CountDownLatch releaseSave = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              saveStarted.countDown();
              releaseSave.await(5, TimeUnit.SECONDS);
              return null;
            })
        .when(repository)
        .save(any());

    UUID runId = UUID.randomUUID();
    SubscriptionOrder order =
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-4", 10L, 100_000L, OffsetDateTime.now());

    Thread acceptThread = Thread.ofVirtual().start(() -> strategy.accept(order));
    assertThat(saveStarted.await(5, TimeUnit.SECONDS)).isTrue();

    strategy.awaitFlush(runId);
    assertThat(strategy.pendingCount()).isEqualTo(1L);

    releaseSave.countDown();
    acceptThread.join(5000);
    strategy.reset(runId);
    assertThat(strategy.pendingCount()).isZero();
  }

  @Test
  void awaitFlushRestoresInterruptFlagWhenInterrupted() throws InterruptedException {
    SubscriptionRepository repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    DirectDbIntakeStrategy strategy = new DirectDbIntakeStrategy(repository, metrics);

    CountDownLatch saveStarted = new CountDownLatch(1);
    CountDownLatch releaseSave = new CountDownLatch(1);
    doAnswer(
            invocation -> {
              saveStarted.countDown();
              releaseSave.await(5, TimeUnit.SECONDS);
              return null;
            })
        .when(repository)
        .save(any());

    UUID runId = UUID.randomUUID();
    SubscriptionOrder order =
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-5", 10L, 100_000L, OffsetDateTime.now());

    Thread acceptThread = Thread.ofVirtual().start(() -> strategy.accept(order));
    assertThat(saveStarted.await(5, TimeUnit.SECONDS)).isTrue();

    AtomicBoolean interruptedAfterFlush = new AtomicBoolean(false);
    Thread flushThread =
        Thread.ofVirtual()
            .start(() -> {
              Thread.currentThread().interrupt();
              strategy.awaitFlush(runId);
              interruptedAfterFlush.set(Thread.currentThread().isInterrupted());
            });

    flushThread.join(5000);
    assertThat(interruptedAfterFlush.get()).isTrue();

    releaseSave.countDown();
    acceptThread.join(5000);
  }
}
