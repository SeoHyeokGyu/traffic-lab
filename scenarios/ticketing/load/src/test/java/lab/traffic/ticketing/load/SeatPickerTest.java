package lab.traffic.ticketing.load;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.HashSet;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class SeatPickerTest {

  /** 이 예는 ticketing-service 의 SeatLayoutTest 에도 똑같이 있다. 한쪽만 바꾸면 없는 좌석을 고르게 된다. */
  @ParameterizedTest
  @CsvSource({
    "0, A-1",
    "24, A-25",
    "25, B-1",
    "499, T-25", // 500석의 마지막 좌석
    "29, B-5", // 30석(25로 나누어떨어지지 않음)의 마지막 좌석
    "649, Z-25", // 26번째 열의 끝
    "650, AA-1", // 27번째 열의 시작
    "675, AB-1",
    "17549, ZZ-25",
    "17550, AAA-1"
  })
  void namesSeatsLikeTheService(int index, String seatId) {
    assertThat(SeatPicker.seatId(index)).isEqualTo(seatId);
  }

  @ParameterizedTest
  @CsvSource({
    "500, 100", // 20열 중 4열
    "700, 150", // 28열 중 5.6열 → 6열
    "100, 25", // 4열이어도 앞 열 하나는 앞쪽
    "30, 25", // 2열
    "25, 25", // 1열이면 모두 앞쪽
    "3, 3"
  })
  void frontIsTwentyPercentOfRowsButAtLeastOne(int seatCount, int frontSeats) {
    assertThat(SeatPicker.frontSeats(seatCount)).isEqualTo(frontSeats);
  }

  @Test
  void frontHeavyPicksTheFrontSixtyPercentOfTheTime() {
    assertThat(frontShare(500, true)).isBetween(0.58, 0.62);
    // 앞 열이 하나뿐이어도 비율은 같다.
    assertThat(frontShare(100, true)).isBetween(0.58, 0.62);
  }

  @Test
  void uniformPicksEverySeatAlike() {
    assertThat(frontShare(500, false)).isBetween(0.18, 0.22);
  }

  @ParameterizedTest
  @ValueSource(ints = {26, 30, 41, 42, 50, 100, 500})
  void aFrontSeatIsNeverLessLikelyThanABackSeat(int seatCount) {
    double front = SeatPicker.frontSeats(seatCount);
    double share = frontShare(seatCount, true);

    // 오차 2% 안에서 비교한다.
    assertThat((share + 0.02) / front)
        .isGreaterThanOrEqualTo((1 - share - 0.02) / (seatCount - front));
  }

  private static double frontShare(int seatCount, boolean frontHeavy) {
    Random random = new Random(1);
    Set<String> front = new HashSet<>();
    IntStream.range(0, SeatPicker.frontSeats(seatCount))
        .forEach(i -> front.add(SeatPicker.seatId(i)));
    int draws = 20_000;
    long hits =
        IntStream.range(0, draws)
            .filter(i -> front.contains(new SeatPicker(seatCount, frontHeavy, random).next()))
            .count();
    return (double) hits / draws;
  }

  @Test
  void neverRepeatsARefusedSeatWhileOthersRemain() {
    for (int seatCount : new int[] {1, 3, 26, 60}) {
      SeatPicker picker = new SeatPicker(seatCount, true, new Random(seatCount));

      Set<String> picked = new HashSet<>();
      IntStream.range(0, seatCount).forEach(i -> picked.add(picker.next()));

      assertThat(picked).hasSize(seatCount);
      assertThat(picker.next()).isIn(picked);
    }
  }
}
