package lab.traffic.subscription.intake;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** P1 전략: Redis Streams 에 적재 후 응답하고, 컨슈머 그룹이 배치로 DB 에 저장한다. */
@Component
public class RedisStreamIntakeStrategy implements IntakeStrategy {

  private static final String GROUP_NAME = "subscription-intake";
  private static final int DEFAULT_WORKER_COUNT = 3;
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;
  private final Duration flushTimeout;
  private final int workerCount;

  private final AtomicBoolean running = new AtomicBoolean(false);
  private final AtomicLong inFlight = new AtomicLong();
  private final List<Thread> workers = new CopyOnWriteArrayList<>();
  private volatile int batchSize = 100;

  @Autowired
  public RedisStreamIntakeStrategy(
      ObjectProvider<StringRedisTemplate> redisTemplateProvider,
      SubscriptionRepository subscriptionRepository,
      SubscriptionMetrics metrics) {
    this(
        redisTemplateProvider,
        subscriptionRepository,
        metrics,
        Duration.ofSeconds(60),
        DEFAULT_WORKER_COUNT);
  }

  RedisStreamIntakeStrategy(
      ObjectProvider<StringRedisTemplate> redisTemplateProvider,
      SubscriptionRepository subscriptionRepository,
      SubscriptionMetrics metrics,
      Duration flushTimeout) {
    this(redisTemplateProvider, subscriptionRepository, metrics, flushTimeout, 1);
  }

  RedisStreamIntakeStrategy(
      ObjectProvider<StringRedisTemplate> redisTemplateProvider,
      SubscriptionRepository subscriptionRepository,
      SubscriptionMetrics metrics,
      Duration flushTimeout,
      int workerCount) {
    this.redisTemplateProvider = redisTemplateProvider;
    this.subscriptionRepository = subscriptionRepository;
    this.metrics = metrics;
    this.flushTimeout = flushTimeout;
    this.workerCount = Math.max(1, workerCount);
  }

  @Override
  public String strategyId() {
    return "redis-stream";
  }

  /** 스트림 컨슈머 그룹을 생성하고 백그라운드 소비 가상 스레드를 시작한다. */
  @Override
  public void start(ActiveRunContext context) {
    reset(context.getRunId());
    StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
    if (redis == null) {
      throw new IllegalStateException("StringRedisTemplate 이 구성되지 않았습니다.");
    }
    UUID runId = context.getRunId();
    this.batchSize = Math.max(1, context.getRedisStreamBatchSize());
    String key = streamKey(runId);
    try {
      redis.opsForStream().createGroup(key, ReadOffset.from("0"), GROUP_NAME);
    } catch (Exception ignored) {
      // 그룹 또는 스트림이 이미 존재하면 그대로 사용한다.
    }
    this.running.set(true);
    for (int i = 1; i <= workerCount; i++) {
      String consumerName = "worker-" + i;
      Thread t =
          Thread.ofVirtual()
              .name("redis-stream-intake-" + runId + "-" + consumerName)
              .start(() -> consume(redis, key, runId, consumerName));
      workers.add(t);
    }
  }

  /** Redis Stream 에 청약 접수를 적재(XADD)하고 미저장 건수를 갱신한다. */
  @Override
  public void accept(SubscriptionOrder order) {
    StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
    if (redis == null) {
      throw new IllegalStateException("StringRedisTemplate 이 구성되지 않았습니다.");
    }
    String payload = MAPPER.writeValueAsString(order);
    redis
        .opsForStream()
        .add(
            StreamRecords.string(Map.of("payload", payload))
                .withStreamKey(streamKey(order.runId())));
    long count = inFlight.incrementAndGet();
    metrics.updatePendingCount(order.runId(), count);
  }

  /** 컨슈머 그룹이 스트림의 모든 접수를 저장 완료할 때까지 대기한다. */
  @Override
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

  @Override
  public long pendingCount() {
    return inFlight.get();
  }

  /** 소비 워커를 종료하고 해당 runId 의 Redis Stream 키를 삭제한다. */
  @Override
  public void reset(UUID runId) {
    running.set(false);
    List<Thread> currentWorkers = new ArrayList<>(workers);
    workers.clear();
    for (Thread currentWorker : currentWorkers) {
      currentWorker.interrupt();
    }
    for (Thread currentWorker : currentWorkers) {
      try {
        currentWorker.join(2000L);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
    inFlight.set(0L);
    if (runId != null) {
      metrics.updatePendingCount(runId, 0L);
      StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
      if (redis != null) {
        redis.delete(streamKey(runId));
      }
    }
  }

  /** XREADGROUP 으로 배치 읽기 후 DB 에 멱등 저장하고 XACK 로 처리 완료를 알린다. */
  private void consume(StringRedisTemplate redis, String key, UUID runId, String consumerName) {
    while (running.get()) {
      try {
        List<MapRecord<String, Object, Object>> records =
            redis
                .opsForStream()
                .read(
                    Consumer.from(GROUP_NAME, consumerName),
                    StreamReadOptions.empty().count(batchSize).block(Duration.ofMillis(200)),
                    StreamOffset.create(key, ReadOffset.lastConsumed()));
        if (records == null || records.isEmpty()) {
          continue;
        }
        List<SubscriptionOrder> orders = new ArrayList<>(records.size());
        List<RecordId> ackIds = new ArrayList<>(records.size());
        for (MapRecord<String, Object, Object> record : records) {
          Object raw = record.getValue().get("payload");
          if (raw != null) {
            orders.add(MAPPER.readValue(raw.toString(), SubscriptionOrder.class));
          }
          ackIds.add(record.getId());
        }
        if (!orders.isEmpty()) {
          subscriptionRepository.saveBatch(orders);
          OffsetDateTime now = OffsetDateTime.now();
          for (SubscriptionOrder order : orders) {
            metrics.recordConfirmationLatency(
                order.runId(), Duration.between(order.receivedAt(), now));
          }
          long remaining = inFlight.updateAndGet(current -> Math.max(0L, current - orders.size()));
          metrics.updatePendingCount(runId, remaining);
        }
        redis.opsForStream().acknowledge(key, GROUP_NAME, ackIds.toArray(RecordId[]::new));
      } catch (Exception e) {
        if (!running.get()) {
          break;
        }
      }
    }
  }

  private static String streamKey(UUID runId) {
    return "subscription:orders:" + runId;
  }
}
