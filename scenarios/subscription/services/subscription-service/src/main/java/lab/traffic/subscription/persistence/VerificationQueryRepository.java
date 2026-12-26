package lab.traffic.subscription.persistence;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 정합성 검증(verify) 전용 집계 쿼리 저장소. */
@Repository
@RequiredArgsConstructor
public class VerificationQueryRepository {

  private final JdbcClient jdbcClient;

  public long countSaved(UUID runId) {
    return jdbcClient
        .sql("SELECT COUNT(*) FROM subscription_order WHERE run_id = :runId")
        .param("runId", runId)
        .query(Long.class)
        .single();
  }

  public long countDuplicateUsers(UUID runId) {
    return jdbcClient
        .sql(
            """
            SELECT COALESCE(SUM(cnt - 1), 0)
            FROM (
              SELECT COUNT(*) AS cnt
              FROM subscription_order
              WHERE run_id = :runId
              GROUP BY user_id
              HAVING COUNT(*) > 1
            ) dup
            """)
        .param("runId", runId)
        .query(Long.class)
        .single();
  }

  public long countAfterDeadline(UUID runId, OffsetDateTime deadlineAt) {
    return jdbcClient
        .sql(
            """
            SELECT COUNT(*)
            FROM subscription_order
            WHERE run_id = :runId AND received_at > :deadlineAt
            """)
        .param("runId", runId)
        .param("deadlineAt", deadlineAt)
        .query(Long.class)
        .single();
  }

  public List<String> findAfterDeadlineSamples(UUID runId, OffsetDateTime deadlineAt, int limit) {
    return jdbcClient
        .sql(
            """
            SELECT CONCAT(user_id, ' (', received_at, ')')
            FROM subscription_order
            WHERE run_id = :runId AND received_at > :deadlineAt
            ORDER BY received_at
            LIMIT :limit
            """)
        .param("runId", runId)
        .param("deadlineAt", deadlineAt)
        .param("limit", limit)
        .query(String.class)
        .list();
  }

  public long sumRequestedQuantity(UUID runId) {
    return jdbcClient
        .sql("SELECT COALESCE(SUM(quantity), 0) FROM subscription_order WHERE run_id = :runId")
        .param("runId", runId)
        .query(Long.class)
        .single();
  }

  public long sumAllocatedShares(UUID runId) {
    return jdbcClient
        .sql(
            """
            SELECT COALESCE(SUM(allocated_shares), 0)
            FROM subscription_allocation
            WHERE run_id = :runId
            """)
        .param("runId", runId)
        .query(Long.class)
        .single();
  }

  public long countAllocatedExceedingRequested(UUID runId) {
    return jdbcClient
        .sql(
            """
            SELECT COUNT(*)
            FROM subscription_allocation
            WHERE run_id = :runId AND allocated_shares > requested_quantity
            """)
        .param("runId", runId)
        .query(Long.class)
        .single();
  }

  public List<String> findAllocatedExceedingRequestedSamples(UUID runId, int limit) {
    return jdbcClient
        .sql(
            """
            SELECT CONCAT(user_id, ' (allocated=', allocated_shares, ', requested=', requested_quantity, ')')
            FROM subscription_allocation
            WHERE run_id = :runId AND allocated_shares > requested_quantity
            ORDER BY user_id
            LIMIT :limit
            """)
        .param("runId", runId)
        .param("limit", limit)
        .query(String.class)
        .list();
  }

  public long countRefundDepositMismatches(UUID runId, long sharePrice) {
    return jdbcClient
        .sql(
            """
            SELECT COUNT(*)
            FROM subscription_allocation
            WHERE run_id = :runId AND (refund_amount + allocated_shares * :sharePrice) <> deposit_amount
            """)
        .param("runId", runId)
        .param("sharePrice", sharePrice)
        .query(Long.class)
        .single();
  }

  public List<String> findRefundDepositMismatchSamples(UUID runId, long sharePrice, int limit) {
    return jdbcClient
        .sql(
            """
            SELECT CONCAT(user_id, ' (refund=', refund_amount, ', allocatedAmount=', allocated_shares * :sharePrice, ', deposit=', deposit_amount, ')')
            FROM subscription_allocation
            WHERE run_id = :runId AND (refund_amount + allocated_shares * :sharePrice) <> deposit_amount
            ORDER BY user_id
            LIMIT :limit
            """)
        .param("runId", runId)
        .param("sharePrice", sharePrice)
        .param("limit", limit)
        .query(String.class)
        .list();
  }

  public long countUnallocatedSubscriptions(UUID runId) {
    return jdbcClient
        .sql(
            """
            SELECT COUNT(*)
            FROM subscription_order o
            LEFT JOIN subscription_allocation a
              ON a.subscription_id = o.subscription_id AND a.run_id = o.run_id
            WHERE o.run_id = :runId
              AND (a.subscription_id IS NULL OR a.allocated_shares < 0 OR a.refund_amount < 0)
            """)
        .param("runId", runId)
        .query(Long.class)
        .single();
  }

  public List<String> findUnallocatedSubscriptionSamples(UUID runId, int limit) {
    return jdbcClient
        .sql(
            """
            SELECT o.user_id
            FROM subscription_order o
            LEFT JOIN subscription_allocation a
              ON a.subscription_id = o.subscription_id AND a.run_id = o.run_id
            WHERE o.run_id = :runId
              AND (a.subscription_id IS NULL OR a.allocated_shares < 0 OR a.refund_amount < 0)
            ORDER BY o.user_id
            LIMIT :limit
            """)
        .param("runId", runId)
        .param("limit", limit)
        .query(String.class)
        .list();
  }
}
