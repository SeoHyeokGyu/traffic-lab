package lab.traffic.ticketing.hold;

import java.util.Optional;
import lab.traffic.ticketing.db.HoldPool;
import lab.traffic.ticketing.internal.Run;
import org.springframework.stereotype.Component;

/** 락 없음. 읽고 나서 점유로 바꾸기까지 다른 요청이 같은 상태를 읽는 것을 막지 않는다. 중복 판매를 보여주는 기준선이라 막아서는 안 된다. */
@Component
class NoLockStrategy implements SeatHoldStrategy {

  private final HoldPool holdPool;

  NoLockStrategy(HoldPool holdPool) {
    this.holdPool = holdPool;
  }

  @Override
  public String id() {
    return "no-lock";
  }

  @Override
  public Optional<String> readStatus(Run run, String seatId) {
    return holdPool
        .jdbc()
        .sql("SELECT status FROM seat WHERE run_id = ? AND seat_id = ?")
        .params(run.id(), seatId)
        .query(String.class)
        .optional();
  }
}
