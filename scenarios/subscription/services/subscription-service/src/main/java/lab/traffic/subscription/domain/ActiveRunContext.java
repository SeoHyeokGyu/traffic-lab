package lab.traffic.subscription.domain;

import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** 현재 실행 중인 청약 실험 컨텍스트. */
@Getter
@RequiredArgsConstructor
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
