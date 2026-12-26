package lab.traffic.subscription.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;

class KafkaIntakeStrategyTest {

  private SubscriptionRepository repository;
  private KafkaSubscriptionConsumer consumer;
  private ObjectProvider<KafkaTemplate<String, String>> provider;
  private KafkaTemplate<String, String> template;
  private KafkaIntakeStrategy strategy;

  @SuppressWarnings("unchecked")
  @BeforeEach
  void setUp() {
    repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    consumer = new KafkaSubscriptionConsumer(repository, metrics);
    provider = mock(ObjectProvider.class);
    template = mock(KafkaTemplate.class);
    strategy = new KafkaIntakeStrategy(provider, consumer);
  }

  @Test
  void throwsWhenKafkaTemplateIsUnavailable() {
    when(provider.getIfAvailable()).thenReturn(null);
    SubscriptionOrder order = sampleOrder(UUID.randomUUID());

    assertThatThrownBy(() -> strategy.accept(order))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("KafkaTemplate");
  }

  @Test
  void tracksPendingUntilConsumerProcessesBatch() {
    when(provider.getIfAvailable()).thenReturn(template);
    when(template.send(
            eq(KafkaTopicConfig.TOPIC_SUBSCRIPTION_ORDERS),
            eq("user-1"),
            org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));

    UUID runId = UUID.randomUUID();
    SubscriptionOrder order = sampleOrder(runId);

    strategy.accept(order);

    ArgumentCaptor<String> payloadCaptor = ArgumentCaptor.forClass(String.class);
    verify(template)
        .send(
            eq(KafkaTopicConfig.TOPIC_SUBSCRIPTION_ORDERS), eq("user-1"), payloadCaptor.capture());
    assertThat(strategy.pendingCount()).isEqualTo(1L);

    consumer.onMessages(List.of(payloadCaptor.getValue()));

    verify(repository).saveBatch(anyList());
    assertThat(strategy.pendingCount()).isZero();
    strategy.awaitFlush(runId);
    strategy.reset(runId);
    assertThat(strategy.pendingCount()).isZero();
  }

  @Test
  void rollsBackPendingCountWhenSendFails() {
    when(provider.getIfAvailable()).thenReturn(template);
    CompletableFuture<SendResult<String, String>> failed =
        CompletableFuture.failedFuture(new RuntimeException("broker down"));
    when(template.send(
            eq(KafkaTopicConfig.TOPIC_SUBSCRIPTION_ORDERS),
            eq("user-1"),
            org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(failed);

    SubscriptionOrder order = sampleOrder(UUID.randomUUID());

    assertThatThrownBy(() -> strategy.accept(order))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Kafka 발행에 실패했습니다");
    assertThat(strategy.pendingCount()).isZero();
  }

  @Test
  void handlesEmptyConsumerMessagesNullResetAndInterruptedSend() {
    consumer.onMessages(null);
    consumer.onMessages(List.of());
    consumer.rollbackPublished(UUID.randomUUID());
    consumer.reset(null);
    assertThat(strategy.pendingCount()).isZero();

    when(provider.getIfAvailable()).thenReturn(template);
    CompletableFuture<SendResult<String, String>> interruptedFuture =
        new CompletableFuture<>() {
          @Override
          public SendResult<String, String> get(long timeout, java.util.concurrent.TimeUnit unit)
              throws InterruptedException {
            throw new InterruptedException("interrupted");
          }
        };
    when(template.send(
            eq(KafkaTopicConfig.TOPIC_SUBSCRIPTION_ORDERS),
            eq("user-1"),
            org.mockito.ArgumentMatchers.anyString()))
        .thenReturn(interruptedFuture);

    assertThatThrownBy(() -> strategy.accept(sampleOrder(UUID.randomUUID())))
        .isInstanceOf(IllegalStateException.class);
    assertThat(Thread.interrupted()).isTrue();
    assertThat(strategy.pendingCount()).isZero();
  }

  private static SubscriptionOrder sampleOrder(UUID runId) {
    return new SubscriptionOrder(
        UUID.randomUUID(), runId, "user-1", 5L, 50_000L, OffsetDateTime.now());
  }

  @Test
  void awaitFlushHandlesTimeoutAsyncDrainAndInterrupt() throws Exception {
    KafkaSubscriptionConsumer fastConsumer =
        new KafkaSubscriptionConsumer(
            repository,
            new SubscriptionMetrics(new SimpleMeterRegistry()),
            java.time.Duration.ofMillis(30));
    UUID runId = UUID.randomUUID();

    // 1. 타임아웃 만료 분기
    fastConsumer.trackPublished(runId);
    fastConsumer.awaitFlush(runId);
    assertThat(fastConsumer.pendingCount()).isEqualTo(1L);

    // 2. 대기 중 다른 스레드가 소비해 0 도달 분기
    KafkaSubscriptionConsumer drainingConsumer =
        new KafkaSubscriptionConsumer(
            repository,
            new SubscriptionMetrics(new SimpleMeterRegistry()),
            java.time.Duration.ofSeconds(2));
    drainingConsumer.trackPublished(runId);
    SubscriptionOrder order = sampleOrder(runId);
    String payload =
        tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(order);
    Thread.ofVirtual()
        .start(
            () -> {
              try {
                Thread.sleep(20);
              } catch (InterruptedException ignored) {
              }
              drainingConsumer.onMessages(List.of(payload));
            });
    drainingConsumer.awaitFlush(runId);
    assertThat(drainingConsumer.pendingCount()).isZero();

    // 3. 대기 중 인터럽트 분기
    Thread.currentThread().interrupt();
    fastConsumer.awaitFlush(runId);
    assertThat(Thread.interrupted()).isTrue();
  }
}
