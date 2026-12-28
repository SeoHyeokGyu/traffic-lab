package lab.traffic.subscription.intake;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.connection.stream.StringRecord;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

class RedisStreamIntakeStrategyTest {

  private ObjectProvider<StringRedisTemplate> provider;
  private StringRedisTemplate redisTemplate;
  private StreamOperations<String, Object, Object> streamOps;
  private SubscriptionRepository repository;
  private RedisStreamIntakeStrategy strategy;

  @SuppressWarnings("unchecked")
  @BeforeEach
  void setUp() {
    provider = mock(ObjectProvider.class);
    redisTemplate = mock(StringRedisTemplate.class);
    streamOps = mock(StreamOperations.class);
    when(redisTemplate.opsForStream()).thenReturn(streamOps);
    repository = mock(SubscriptionRepository.class);
    SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
    strategy = new RedisStreamIntakeStrategy(provider, repository, metrics);
  }

  @Test
  void throwsWhenRedisTemplateIsUnavailable() {
    when(provider.getIfAvailable()).thenReturn(null);
    UUID runId = UUID.randomUUID();
    ActiveRunContext context =
        new ActiveRunContext(
            runId,
            "redis-stream",
            "single-batch",
            1000L,
            10L,
            10_000L,
            OffsetDateTime.now().plusSeconds(60),
            10L,
            3,
            100,
            100,
            100L,
            100,
            4);
    SubscriptionOrder order =
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-1", 5L, 50_000L, OffsetDateTime.now());

    assertThatThrownBy(() -> strategy.start(context))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("StringRedisTemplate");
    assertThatThrownBy(() -> strategy.accept(order))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("StringRedisTemplate");
  }

  @Test
  void addsStreamRecordAndClearsOnReset() {
    when(provider.getIfAvailable()).thenReturn(redisTemplate);
    when(streamOps.add(any(StringRecord.class))).thenReturn(RecordId.of("1-0"));

    UUID runId = UUID.randomUUID();
    SubscriptionOrder order =
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-1", 5L, 50_000L, OffsetDateTime.now());

    strategy.accept(order);

    verify(streamOps).add(any(StringRecord.class));
    assertThat(strategy.pendingCount()).isEqualTo(1L);

    strategy.reset(runId);

    assertThat(strategy.pendingCount()).isZero();
    verify(redisTemplate).delete("subscription:orders:" + runId);
    strategy.reset(null);
  }

  @SuppressWarnings("unchecked")
  @Test
  void consumesStreamRecordsAndAcknowledgesBatch() throws Exception {
    when(provider.getIfAvailable()).thenReturn(redisTemplate);
    when(streamOps.add(any(StringRecord.class))).thenReturn(RecordId.of("1-0"));
    when(streamOps.createGroup(anyString(), any(), anyString()))
        .thenThrow(new IllegalStateException("already exists"));

    UUID runId = UUID.randomUUID();
    SubscriptionOrder order =
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-1", 5L, 50_000L, OffsetDateTime.now());
    String json = JsonMapper.builder().build().writeValueAsString(order);

    MapRecord<String, Object, Object> validRecord =
        StreamRecords.mapBacked(Map.<Object, Object>of("payload", json))
            .withStreamKey("subscription:orders:" + runId)
            .withId(RecordId.of("1-0"));
    MapRecord<String, Object, Object> emptyRecord =
        StreamRecords.mapBacked(Map.<Object, Object>of())
            .withStreamKey("subscription:orders:" + runId)
            .withId(RecordId.of("2-0"));

    CountDownLatch acceptedLatch = new CountDownLatch(1);
    CountDownLatch emptyReadLatch = new CountDownLatch(1);
    AtomicInteger reads = new AtomicInteger();
    when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
        .thenAnswer(inv -> {
          int n = reads.incrementAndGet();
          if (n == 1) {
            return null;
          }
          if (n == 2) {
            // accept()가 inFlight를 1로 증가시킨 뒤에 validRecord를 소비하도록 보장
            acceptedLatch.await(2, TimeUnit.SECONDS);
            return List.of(validRecord);
          }
          if (n == 3) {
            return List.of(emptyRecord);
          }
          if (n == 4) {
            throw new RuntimeException("transient redis error");
          }
          if (n == 5) {
            emptyReadLatch.countDown();
            return List.of();
          }
          // reset() 호출 전까지 Mockito 목을 tight-spin하지 않도록 대기
          try {
            Thread.sleep(10);
          } catch (InterruptedException ignored) {
            // reset() 인터럽트 시 while (running.get()) == false 분기를 타도록 정상 반환
          }
          return List.of();
        });

    ActiveRunContext context =
        new ActiveRunContext(
            runId,
            "redis-stream",
            "single-batch",
            1000L,
            10L,
            10_000L,
            OffsetDateTime.now().plusSeconds(60),
            10L,
            3,
            100,
            100,
            100L,
            10,
            4);

    strategy.start(context);
    strategy.accept(order);
    acceptedLatch.countDown();
    strategy.awaitFlush(runId);
    assertThat(emptyReadLatch.await(2, TimeUnit.SECONDS)).isTrue();

    verify(repository, atLeastOnce()).saveBatch(anyList());
    verify(streamOps, atLeastOnce()).acknowledge(anyString(), anyString(), any(RecordId[].class));
    assertThat(strategy.pendingCount()).isZero();

    strategy.reset(runId);

    // 2차 시작: read() 블로킹 도중 reset() 인터럽트로 catch 블록의 if (!running.get()) break; 분기 커버
    CountDownLatch blockingReadLatch = new CountDownLatch(1);
    when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
        .thenAnswer(inv -> {
          blockingReadLatch.countDown();
          Thread.sleep(500);
          return List.of();
        });
    strategy.start(context);
    assertThat(blockingReadLatch.await(2, TimeUnit.SECONDS)).isTrue();
    strategy.reset(runId);
  }

  @Test
  void awaitFlushHandlesTimeoutAndInterrupt() {
    RedisStreamIntakeStrategy fastStrategy =
        new RedisStreamIntakeStrategy(
            provider,
            repository,
            new SubscriptionMetrics(new SimpleMeterRegistry()),
            java.time.Duration.ofMillis(30));
    when(provider.getIfAvailable()).thenReturn(redisTemplate);
    when(streamOps.add(any(StringRecord.class))).thenReturn(RecordId.of("1-0"));

    UUID runId = UUID.randomUUID();
    fastStrategy.accept(
        new SubscriptionOrder(
            UUID.randomUUID(), runId, "user-1", 5L, 50_000L, OffsetDateTime.now()));
    fastStrategy.awaitFlush(runId);
    assertThat(fastStrategy.pendingCount()).isEqualTo(1L);

    Thread.currentThread().interrupt();
    fastStrategy.awaitFlush(runId);
    assertThat(Thread.interrupted()).isTrue();
  }

  @SuppressWarnings("unchecked")
  @Test
  void startsMultipleWorkersAndStopsAllOnReset() throws Exception {
    RedisStreamIntakeStrategy multiWorkerStrategy =
        new RedisStreamIntakeStrategy(
            provider,
            repository,
            new SubscriptionMetrics(new SimpleMeterRegistry()),
            java.time.Duration.ofMillis(50),
            3);
    when(provider.getIfAvailable()).thenReturn(redisTemplate);
    CountDownLatch allWorkersReading = new CountDownLatch(3);
    when(streamOps.read(any(Consumer.class), any(StreamReadOptions.class), any(StreamOffset.class)))
        .thenAnswer(inv -> {
          allWorkersReading.countDown();
          try {
            Thread.sleep(10);
          } catch (InterruptedException ignored) {
          }
          return List.of();
        });

    UUID runId = UUID.randomUUID();
    ActiveRunContext context =
        new ActiveRunContext(
            runId,
            "redis-stream",
            "single-batch",
            1000L,
            10L,
            10_000L,
            OffsetDateTime.now().plusSeconds(60),
            10L,
            3,
            100,
            100,
            100L,
            100,
            4);

    multiWorkerStrategy.start(context);
    assertThat(allWorkersReading.await(2, TimeUnit.SECONDS)).isTrue();
    multiWorkerStrategy.reset(runId);
  }
}
