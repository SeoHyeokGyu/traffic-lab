package lab.traffic.delivery.repository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lab.traffic.delivery.domain.FailReason;
import lab.traffic.delivery.domain.OrderStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 데이터 모델 §4.2 {@code orders}. */
@Repository
public class OrderRepository {

  private final JdbcClient jdbcClient;

  public OrderRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  public void deleteByRunId(UUID runId) {
    jdbcClient.sql("DELETE FROM orders WHERE run_id = :runId").param("runId", runId).update();
  }

  public void insertPending(
      UUID orderId,
      UUID runId,
      String userId,
      String storeId,
      int amount,
      OffsetDateTime createdAt) {
    jdbcClient
        .sql(
            """
            INSERT INTO orders (order_id, run_id, user_id, store_id, amount, status, payment_attempts, created_at)
            VALUES (:orderId, :runId, :userId, :storeId, :amount, :status, 0, :createdAt)
            """)
        .param("orderId", orderId)
        .param("runId", runId)
        .param("userId", userId)
        .param("storeId", storeId)
        .param("amount", amount)
        .param("status", OrderStatus.PENDING.name())
        .param("createdAt", createdAt)
        .update();
  }

  public void markCompleted(UUID orderId, UUID paymentId, OffsetDateTime finishedAt) {
    jdbcClient
        .sql(
            """
            UPDATE orders SET status = :status, payment_id = :paymentId, payment_attempts = 1,
                   payment_finished_at = :finishedAt, completed_at = :finishedAt
            WHERE order_id = :orderId
            """)
        .param("status", OrderStatus.COMPLETED.name())
        .param("paymentId", paymentId)
        .param("finishedAt", finishedAt)
        .param("orderId", orderId)
        .update();
  }

  /** 결제 API가 503 이거나 연결을 거절해 승인되지 않은 것이 확실한 경우(§4.2). */
  public void markFailedImmediate(UUID orderId, FailReason reason, OffsetDateTime finishedAt) {
    jdbcClient
        .sql(
            """
            UPDATE orders SET status = :status, fail_reason = :reason, payment_attempts = 1,
                   payment_finished_at = :finishedAt, failed_at = :finishedAt
            WHERE order_id = :orderId
            """)
        .param("status", OrderStatus.FAILED.name())
        .param("reason", reason.name())
        .param("finishedAt", finishedAt)
        .param("orderId", orderId)
        .update();
  }

  /** 타임아웃이나 연결 끊김으로 승인 여부를 모를 때(§4.2). 확인 작업이 나중에 상태를 확정한다. */
  public void markPaymentUnknown(UUID orderId, OffsetDateTime finishedAt) {
    jdbcClient
        .sql(
            """
            UPDATE orders SET status = :status, payment_attempts = 1, payment_finished_at = :finishedAt
            WHERE order_id = :orderId
            """)
        .param("status", OrderStatus.PAYMENT_UNKNOWN.name())
        .param("finishedAt", finishedAt)
        .param("orderId", orderId)
        .update();
  }

  public List<UUID> findPaymentUnknownOrderIds(UUID runId) {
    return jdbcClient
        .sql("SELECT order_id FROM orders WHERE run_id = :runId AND status = :status")
        .param("runId", runId)
        .param("status", OrderStatus.PAYMENT_UNKNOWN.name())
        .query(UUID.class)
        .list();
  }

  /** 확인 작업이 상태를 확정할 때(§4.2 "확인 작업"). */
  public void markReconciledFailed(UUID orderId, FailReason reason, OffsetDateTime now) {
    jdbcClient
        .sql(
            """
            UPDATE orders SET status = :status, fail_reason = :reason, failed_at = :now,
                   reconciled_at = :now, reconcile_attempts = reconcile_attempts + 1
            WHERE order_id = :orderId AND status = :pending
            """)
        .param("status", OrderStatus.FAILED.name())
        .param("reason", reason.name())
        .param("now", now)
        .param("orderId", orderId)
        .param("pending", OrderStatus.PAYMENT_UNKNOWN.name())
        .update();
  }

  public void incrementReconcileAttempt(UUID orderId) {
    jdbcClient
        .sql(
            "UPDATE orders SET reconcile_attempts = reconcile_attempts + 1 WHERE order_id = :orderId")
        .param("orderId", orderId)
        .update();
  }

  /** {@code noPendingOrder}: 처리 중(PENDING · PAYMENT_UNKNOWN)으로 남은 주문 수. */
  public int countPendingOrUnknown(UUID runId) {
    return jdbcClient
        .sql("SELECT count(*) FROM orders WHERE run_id = :runId AND status IN (:pending, :unknown)")
        .param("runId", runId)
        .param("pending", OrderStatus.PENDING.name())
        .param("unknown", OrderStatus.PAYMENT_UNKNOWN.name())
        .query(Integer.class)
        .single();
  }

  public int countByStatus(UUID runId, OrderStatus status) {
    return jdbcClient
        .sql("SELECT count(*) FROM orders WHERE run_id = :runId AND status = :status")
        .param("runId", runId)
        .param("status", status.name())
        .query(Integer.class)
        .single();
  }

  public List<UUID> findOrderIdsByStatus(UUID runId, OrderStatus status) {
    return jdbcClient
        .sql("SELECT order_id FROM orders WHERE run_id = :runId AND status = :status")
        .param("runId", runId)
        .param("status", status.name())
        .query(UUID.class)
        .list();
  }
}
