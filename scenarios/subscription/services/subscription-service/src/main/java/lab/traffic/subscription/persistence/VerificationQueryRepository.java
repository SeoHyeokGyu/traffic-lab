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
}
