package lab.traffic.ticketing.hold;

import java.util.Optional;
import lab.traffic.ticketing.internal.Run;

/**
 * 좌석 점유 전략. 전략끼리 다른 것은 좌석 상태를 읽는 방법뿐이다. 트랜잭션 경계와 나머지 문장은 {@link SeatHoldService} 에 하나만 두어 비교에 다른
 * 차이가 섞이지 않게 한다.
 */
interface SeatHoldStrategy {

  /** manifest 의 전략 ID. */
  String id();

  /** 점유 트랜잭션 안에서 좌석 상태를 읽는다. 없는 좌석이면 빈 값. */
  Optional<String> readStatus(Run run, String seatId);
}
