package lab.traffic.subscription.domain;

import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import lombok.Getter;

/** 현재 실행 중인 청약 실험 컨텍스트. */
@Getter
public class ActiveRunContext {

  private final UUID runId;
  private final String intakeStrategyId;
  private final String allocationStrategyId;
  private final long totalShares;
  private final long maxSharesPerUser;
  private final long sharePrice;
  private final OffsetDateTime deadlineAt;
  private final long afterDeadlineSeconds;
  private final int kafkaConsumerCount;
  private final int kafkaBatchSize;
  private final int inMemoryBatchSize;
  private final long inMemoryFlushIntervalMillis;
  private final int redisStreamBatchSize;
  private final int allocationPartitions;
  private final AtomicLong acceptedCount = new AtomicLong();
  private final Set<String> claimedUsers = ConcurrentHashMap.newKeySet();

  public ActiveRunContext(
      UUID runId,
      String intakeStrategyId,
      String allocationStrategyId,
      long totalShares,
      long maxSharesPerUser,
      long sharePrice,
      OffsetDateTime deadlineAt,
      long afterDeadlineSeconds,
      int kafkaConsumerCount,
      int kafkaBatchSize,
      int inMemoryBatchSize,
      long inMemoryFlushIntervalMillis,
      int redisStreamBatchSize,
      int allocationPartitions) {
    this.runId = runId;
    this.intakeStrategyId = intakeStrategyId;
    this.allocationStrategyId = allocationStrategyId;
    this.totalShares = totalShares;
    this.maxSharesPerUser = maxSharesPerUser;
    this.sharePrice = sharePrice;
    this.deadlineAt = deadlineAt;
    this.afterDeadlineSeconds = afterDeadlineSeconds;
    this.kafkaConsumerCount = kafkaConsumerCount;
    this.kafkaBatchSize = kafkaBatchSize;
    this.inMemoryBatchSize = inMemoryBatchSize;
    this.inMemoryFlushIntervalMillis = inMemoryFlushIntervalMillis;
    this.redisStreamBatchSize = redisStreamBatchSize;
    this.allocationPartitions = allocationPartitions;
  }

  public boolean tryClaimUser(String userId) {
    return claimedUsers.add(userId);
  }

  public void releaseClaimedUser(String userId) {
    claimedUsers.remove(userId);
  }

  public long incrementAccepted() {
    return acceptedCount.incrementAndGet();
  }

  public long acceptedCount() {
    return acceptedCount.get();
  }
}
