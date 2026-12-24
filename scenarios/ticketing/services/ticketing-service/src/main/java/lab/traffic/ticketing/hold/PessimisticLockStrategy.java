package lab.traffic.ticketing.hold;

import java.time.Duration;
import java.util.Optional;
import lab.traffic.ticketing.db.HoldPool;
import lab.traffic.ticketing.internal.Run;
import org.springframework.stereotype.Component;

/** DB 비관적 락. 좌석 행을 잡고 읽어, 같은 좌석의 다음 요청은 이 트랜잭션이 끝난 뒤의 상태를 본다. */
@Component
class PessimisticLockStrategy implements SeatHoldStrategy {

  private final HoldPool holdPool;

  PessimisticLockStrategy(HoldPool holdPool) {
    this.holdPool = holdPool;
  }

  @Override
  public String id() {
    return "pessimistic-lock";
  }

  @Override
  public Optional<String> readStatus(Run run, String seatId) {
    long startNanos = System.nanoTime();
    Optional<String> status =
        holdPool
            .jdbc()
            .sql("SELECT status FROM seat WHERE run_id = ? AND seat_id = ? FOR UPDATE")
            .params(run.id(), seatId)
            .query(String.class)
            .optional();
    run.metrics().lockAcquired(Duration.ofNanos(System.nanoTime() - startNanos));
    return status;
  }
}
