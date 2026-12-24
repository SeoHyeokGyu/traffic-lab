package lab.traffic.ticketing.hold;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import lab.traffic.ticketing.db.HoldPool;
import lab.traffic.ticketing.internal.Run;
import org.springframework.stereotype.Service;

/**
 * 좌석 점유. 두 전략 모두 한 트랜잭션에서 제한 시간 설정 → 좌석 상태 읽기 → 점유 기록 → 좌석 갱신을 보낸다. 차이는 상태를 읽는 문장의 {@code FOR
 * UPDATE} 하나다.
 *
 * <p>락 순서: 점유는 좌석 행 하나만 잡는다. 결제와 만료는 점유 행 → 좌석 행 순서로 잡는다. 좌석을 잡은 채 점유 행을 기다리는 트랜잭션이 없으므로 서로 맞물려 멈추지
 * 않는다.
 */
@Service
class SeatHoldService {

  record HeldSeat(UUID holdId, String seatId, OffsetDateTime expiresAt) {}

  private final HoldPool holdPool;
  private final HoldTransaction transaction;
  private final Map<String, SeatHoldStrategy> strategies;

  SeatHoldService(
      HoldPool holdPool, HoldTransaction transaction, List<SeatHoldStrategy> strategies) {
    this.holdPool = holdPool;
    this.transaction = transaction;
    this.strategies =
        strategies.stream()
            .collect(Collectors.toUnmodifiableMap(SeatHoldStrategy::id, Function.identity()));
  }

  HeldSeat hold(Run run, String seatId, String userId) {
    SeatHoldStrategy strategy = strategies.get(run.plan().seatHoldStrategy());
    return transaction.execute(
        run.plan().lockWait(),
        () -> {
          String status =
              strategy.readStatus(run, seatId).orElseThrow(HoldRefusedException::seatNotFound);
          if (!"AVAILABLE".equals(status)) {
            throw run.isSoldOut()
                ? HoldRefusedException.soldOut()
                : HoldRefusedException.seatTaken();
          }
          UUID holdId = UUID.randomUUID();
          OffsetDateTime expiresAt = insertHold(run, holdId, seatId, userId);
          markHeld(run, holdId, seatId);
          return new HeldSeat(holdId, seatId, expiresAt);
        });
  }

  /** 시각은 DB 시계 하나로 잰다. 트랜잭션 시작 시각(now())을 쓰면 락을 기다린 만큼 점유 시간이 짧아진다. */
  private OffsetDateTime insertHold(Run run, UUID holdId, String seatId, String userId) {
    return holdPool
        .jdbc()
        .sql(
            """
            INSERT INTO seat_hold (hold_id, run_id, seat_id, user_id, status, held_at, expires_at)
            VALUES (?, ?, ?, ?, 'HELD', statement_timestamp(),
                    statement_timestamp() + make_interval(secs => ?))
            RETURNING expires_at
            """)
        .params(holdId, run.id(), seatId, userId, run.plan().holdTime().toSeconds())
        .query(OffsetDateTime.class)
        .single();
  }

  /** 상태를 조건으로 걸지 않는다. 걸면 "락 없음"에서도 두 번째 점유가 막혀 기준선이 사라진다. */
  private void markHeld(Run run, UUID holdId, String seatId) {
    holdPool
        .jdbc()
        .sql(
            """
            UPDATE seat SET status = 'HELD', current_hold_id = ?, version = version + 1,
                            updated_at = statement_timestamp()
            WHERE run_id = ? AND seat_id = ?
            """)
        .params(holdId, run.id(), seatId)
        .update();
  }
}
