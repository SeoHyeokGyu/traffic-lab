package lab.traffic.subscription.intake;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
  private static final String CONSUMER_NAME = "worker-1";
  private static final JsonMapper MAPPER = JsonMapper.builder().build();

  private final ObjectProvider<StringRedisTemplate> redisTemplateProvider;
  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;
  private final Duration flushTimeout;

  private final AtomicBoolean running = new AtomicBoolean(false);
  private final AtomicLong inFlight = new AtomicLong();
  private volatile int batchSize = 100;
  private volatile Thread worker;

  @Autowired
  public RedisStreamIntakeStrategy(
      ObjectProvider<StringRedisTemplate> redisTemplateProvider,
      SubscriptionRepository subscriptionRepository,
      SubscriptionMetrics metrics) {
    this(redisTemplateProvider, subscriptionRepository, metrics, Duration.ofSeconds(60));
  }

  RedisStreamIntakeStrategy(
      ObjectProvider<StringRedisTemplate> redisTemplateProvider,
      SubscriptionRepository subscriptionRepository,
      SubscriptionMetrics metrics,
      Duration flushTimeout) {
    this.redisTemplateProvider = redisTemplateProvider;
    this.subscriptionRepository = subscriptionRepository;
    this.metrics = metrics;
    this.flushTimeout = flushTimeout;
  }

  @Override
  public String strategyId() {
    return "redis-stream";
  }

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
    this.worker =
        Thread.ofVirtual()
            .name("redis-stream-intake-" + runId)
            .start(() -> consume(redis, key, runId));
  }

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
    inFlight.set(0L);
    if (runId != null) {
      metrics.updatePendingCount(runId, 0L);
      StringRedisTemplate redis = redisTemplateProvider.getIfAvailable();
      if (redis != null) {
        redis.delete(streamKey(runId));
      }
    }
  }

  private void consume(StringRedisTemplate redis, String key, UUID runId) {
    while (running.get()) {
      try {
        List<MapRecord<String, Object, Object>> records =
            redis
                .opsForStream()
                .read(
                    Consumer.from(GROUP_NAME, CONSUMER_NAME),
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
