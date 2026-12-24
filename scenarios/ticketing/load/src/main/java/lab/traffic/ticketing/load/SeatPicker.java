package lab.traffic.ticketing.load;

import java.util.HashSet;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * 가상 사용자 한 명의 좌석 고르기. 한 번 거절된 좌석은 다른 좌석이 남아 있는 한 다시 고르지 않는다.
 *
 * <p>좌석 ID 규칙(한 열 25석, A ~ Z, AA, AB, ...)은 ticketing-service 의 SeatLayout 과 같아야 한다. 이 모듈은 서비스를 참조할
 * 수 없어(기능 명세 §7.1) 두 모듈의 테스트가 같은 예를 확인한다.
 */
final class SeatPicker {

  static final int SEATS_PER_ROW = 25;

  /** 앞자리에 몰림: 앞쪽 20% 열을 60% 확률로 고른다(기능 명세 §5.1). */
  private static final double FRONT_ROWS = 0.2;

  private static final double FRONT_PROBABILITY = 0.6;

  private final int seatCount;
  private final int frontSeats;
  private final boolean frontHeavy;
  private final RandomGenerator random;
  private final Set<Integer> tried = new HashSet<>();

  SeatPicker(int seatCount, boolean frontHeavy, RandomGenerator random) {
    this.seatCount = seatCount;
    this.frontSeats = frontSeats(seatCount);
    this.frontHeavy = frontHeavy && isFrontDenser(frontSeats, seatCount);
    this.random = random;
  }

  /** 앞쪽 구역의 좌석 수. 다섯 열이 안 돼도 앞 열 하나는 앞쪽이다. 한 열뿐이면 모든 좌석이 앞쪽이라 고르게 고르는 것과 같다. */
  static int frontSeats(int seatCount) {
    int rows = Math.ceilDiv(seatCount, SEATS_PER_ROW);
    int frontRows = Math.max(1, (int) Math.round(rows * FRONT_ROWS));
    return Math.min(frontRows * SEATS_PER_ROW, seatCount);
  }

  /**
   * 앞 구역 좌석 하나가 뒤 구역 좌석 하나보다 더 자주 뽑히는지. 26 ~ 41석은 앞 한 열을 빼면 뒤에 몇 석만 남아, 40% 를 그대로 주면 오히려 뒤로 몰린다.
   * 그때는 고르게 고른다.
   */
  private static boolean isFrontDenser(int frontSeats, int seatCount) {
    return FRONT_PROBABILITY * (seatCount - frontSeats) > (1 - FRONT_PROBABILITY) * frontSeats;
  }

  String next() {
    if (tried.size() >= seatCount) {
      tried.clear();
    }
    int seat;
    do {
      seat = draw();
    } while (!tried.add(seat));
    return seatId(seat);
  }

  private int draw() {
    if (!frontHeavy) {
      return random.nextInt(seatCount);
    }
    return random.nextDouble() < FRONT_PROBABILITY
        ? random.nextInt(frontSeats)
        : random.nextInt(frontSeats, seatCount);
  }

  static String seatId(int index) {
    StringBuilder row = new StringBuilder();
    for (int rest = index / SEATS_PER_ROW; rest >= 0; rest = rest / 26 - 1) {
      row.insert(0, (char) ('A' + rest % 26));
    }
    return row + "-" + (index % SEATS_PER_ROW + 1);
  }
}
