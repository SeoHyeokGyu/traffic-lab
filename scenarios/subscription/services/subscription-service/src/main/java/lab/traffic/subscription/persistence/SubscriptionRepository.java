package lab.traffic.subscription.persistence;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.domain.AllocationRecord;
import lab.traffic.subscription.domain.SubscriptionOrder;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * 청약 데이터 저장소.
 *
 * <p>단건 접수·회차 관리는 JPA 리포지토리를 사용하고, 대량 배치 INSERT(ON CONFLICT DO NOTHING)·배정 저장·reset 정리는
 * JdbcTemplate/ JdbcClient 로 직접 제어한다(결정 016).
 */
@Repository
@RequiredArgsConstructor
public class SubscriptionRepository {

  private static final String INSERT_ORDER_BATCH_SQL =
      """
      INSERT INTO subscription_order (
        subscription_id, run_id, user_id, quantity, deposit_amount, received_at, persisted_at
      ) VALUES (?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT DO NOTHING
      """;

  private static final String INSERT_ALLOCATION_BATCH_SQL =
      """
      INSERT INTO subscription_allocation (
        subscription_id, run_id, user_id, requested_quantity, allocated_shares,
        deposit_amount, refund_amount, allocated_at
      ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
      ON CONFLICT (subscription_id) DO NOTHING
      """;

  private final SubscriptionRoundJpaRepository roundJpaRepository;
  private final SubscriptionOrderJpaRepository orderJpaRepository;
  private final JdbcClient jdbcClient;
  private final JdbcTemplate jdbcTemplate;

  /** 실험 시작 시 공모주 회차 메타데이터를 저장한다. */
  @Transactional
  public void createRound(ActiveRunContext context) {
    roundJpaRepository.save(
        SubscriptionRoundEntity.builder()
            .runId(context.getRunId())
            .totalShares(context.getTotalShares())
            .maxSharesPerUser(context.getMaxSharesPerUser())
            .sharePrice(context.getSharePrice())
            .deadlineAt(context.getDeadlineAt())
            .intakeStrategy(context.getIntakeStrategyId())
            .allocationStrategy(context.getAllocationStrategyId())
            .createdAt(OffsetDateTime.now())
            .build());
  }

  /** 단건 접수(direct-db) 전략에서 청약 1건을 즉시 저장한다. */
  @Transactional
  public void save(SubscriptionOrder order) {
    orderJpaRepository.save(
        SubscriptionOrderEntity.builder()
            .subscriptionId(order.subscriptionId())
            .runId(order.runId())
            .userId(order.userId())
            .quantity(order.quantity())
            .depositAmount(order.depositAmount())
            .receivedAt(order.receivedAt())
            .persistedAt(OffsetDateTime.now())
            .build());
  }

  /** 비동기 버퍼 전략에서 모은 청약 목록을 ON CONFLICT DO NOTHING 으로 멱등 배치 저장한다. */
  @Transactional
  public void saveBatch(List<SubscriptionOrder> orders) {
    if (orders.isEmpty()) {
      return;
    }
    OffsetDateTime persistedAt = OffsetDateTime.now();
    jdbcTemplate.batchUpdate(
        INSERT_ORDER_BATCH_SQL,
        orders,
        orders.size(),
        (ps, order) -> {
          ps.setObject(1, order.subscriptionId());
          ps.setObject(2, order.runId());
          ps.setString(3, order.userId());
          ps.setLong(4, order.quantity());
          ps.setLong(5, order.depositAmount());
          ps.setObject(6, order.receivedAt());
          ps.setObject(7, persistedAt);
        });
  }

  /** 마감 후 배정 배치 계산을 위해 해당 runId 의 전체 청약 목록을 조회한다. */
  public List<SubscriptionOrder> findOrdersByRunId(UUID runId) {
    return jdbcClient
        .sql(
            """
            SELECT subscription_id, run_id, user_id, quantity, deposit_amount, received_at
            FROM subscription_order
            WHERE run_id = :runId
            ORDER BY subscription_id
            """)
        .param("runId", runId)
        .query(
            (rs, rowNum) ->
                new SubscriptionOrder(
                    rs.getObject("subscription_id", UUID.class),
                    rs.getObject("run_id", UUID.class),
                    rs.getString("user_id"),
                    rs.getLong("quantity"),
                    rs.getLong("deposit_amount"),
                    rs.getObject("received_at", OffsetDateTime.class)))
        .list();
  }

  /** 배정 및 환불액 계산 결과를 배치 INSERT 로 저장한다. */
  @Transactional
  public void saveAllocationsBatch(List<AllocationRecord> allocations) {
    if (allocations.isEmpty()) {
      return;
    }
    jdbcTemplate.batchUpdate(
        INSERT_ALLOCATION_BATCH_SQL,
        allocations,
        allocations.size(),
        (ps, allocation) -> {
          ps.setObject(1, allocation.subscriptionId());
          ps.setObject(2, allocation.runId());
          ps.setString(3, allocation.userId());
          ps.setLong(4, allocation.requestedQuantity());
          ps.setLong(5, allocation.allocatedShares());
          ps.setLong(6, allocation.depositAmount());
          ps.setLong(7, allocation.refundAmount());
          ps.setObject(8, allocation.allocatedAt());
        });
  }

  /** 실험 종료·초기화 시 해당 runId 의 배정·청약·회차 데이터를 역순으로 삭제한다. */
  @Transactional
  public void deleteByRunId(UUID runId) {
    jdbcClient
        .sql("DELETE FROM subscription_allocation WHERE run_id = :runId")
        .param("runId", runId)
        .update();
    jdbcClient
        .sql("DELETE FROM subscription_order WHERE run_id = :runId")
        .param("runId", runId)
        .update();
    jdbcClient
        .sql("DELETE FROM subscription_round WHERE run_id = :runId")
        .param("runId", runId)
        .update();
  }
}
