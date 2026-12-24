package lab.traffic.ticketing.hold;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import lab.traffic.ticketing.db.HoldPool;
import lab.traffic.ticketing.internal.Run;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * 결제. 두 점유 전략이 같은 코드를 쓴다.
 *
 * <p>자기 점유 행만 보고 정한다. "락 없음"에서는 두 번째 점유가 {@code current_hold_id} 를 덮으므로, 좌석을 보고 정하면 첫 구매자를 돌려보내 중복
 * 판매가 가려진다.
 */
@Service
@RequiredArgsConstructor
class PaymentService {

  /** 결제는 점유 행과 좌석 행을 차례로 기다릴 수 있다. 커넥션 대기까지 더해도 부하 생성기의 제한 시간(10초) 안이어야 한다. */
  private static final Duration LOCK_WAIT = Duration.ofSeconds(2);

  record PaidSeat(UUID paymentId, UUID holdId, String seatId) {}

  private record PaidHold(String seatId, String userId) {}

  private final HoldPool holdPool;
  private final HoldTransaction transaction;

  PaidSeat pay(Run run, UUID holdId) {
    return transaction.execute(
        LOCK_WAIT,
        () -> {
          Optional<PaidHold> paid = markPaid(run, holdId);
          if (paid.isEmpty()) {
            return alreadyPaid(run, holdId);
          }
          UUID paymentId = UUID.randomUUID();
          insertPayment(run, holdId, paymentId, paid.get().userId());
          markSold(run, holdId, paid.get().seatId());
          return new PaidSeat(paymentId, holdId, paid.get().seatId());
        });
  }

  /** 만료 작업과 겹치면 점유 행의 락을 먼저 잡은 쪽만 상태를 바꾼다. 늦은 쪽은 바뀐 상태를 다시 읽어 조건에 맞지 않는다. */
  private Optional<PaidHold> markPaid(Run run, UUID holdId) {
    return holdPool
        .jdbc()
        .sql(
            """
            UPDATE seat_hold SET status = 'PAID', paid_at = statement_timestamp()
            WHERE hold_id = ? AND run_id = ? AND status = 'HELD'
              AND expires_at > statement_timestamp()
            RETURNING seat_id, user_id
            """)
        .params(holdId, run.id())
        .query((rs, row) -> new PaidHold(rs.getString("seat_id"), rs.getString("user_id")))
        .optional();
  }

  /** 같은 점유를 다시 결제하면 처음 결과를 돌려준다. 그 밖에는 만료됐거나 없는 점유다. */
  private PaidSeat alreadyPaid(Run run, UUID holdId) {
    PaidSeat existing =
        holdPool
            .jdbc()
            .sql(
                """
                SELECT h.seat_id, p.payment_id
                FROM seat_hold h LEFT JOIN payment p ON p.hold_id = h.hold_id
                WHERE h.hold_id = ? AND h.run_id = ?
                """)
            .params(holdId, run.id())
            .query(
                (rs, row) ->
                    new PaidSeat(
                        rs.getObject("payment_id", UUID.class), holdId, rs.getString("seat_id")))
            .optional()
            .orElseThrow(HoldRefusedException::holdNotFound);
    if (existing.paymentId() == null) {
      throw HoldRefusedException.holdExpired();
    }
    return existing;
  }

  private void insertPayment(Run run, UUID holdId, UUID paymentId, String userId) {
    holdPool
        .jdbc()
        .sql(
            """
            INSERT INTO payment (payment_id, run_id, hold_id, user_id, paid_at)
            VALUES (?, ?, ?, ?, statement_timestamp())
            """)
        .params(paymentId, run.id(), holdId, userId)
        .update();
  }

  private void markSold(Run run, UUID holdId, String seatId) {
    holdPool
        .jdbc()
        .sql(
            """
            UPDATE seat SET status = 'SOLD', current_hold_id = ?, version = version + 1,
                            updated_at = statement_timestamp()
            WHERE run_id = ? AND seat_id = ?
            """)
        .params(holdId, run.id(), seatId)
        .update();
  }
}
