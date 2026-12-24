package lab.traffic.ticketing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.stream.IntStream;
import lab.traffic.ticketing.internal.SeatLayout.Seat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** 이 예는 부하 모듈(scenarios/ticketing/load)의 테스트에도 똑같이 있다. 한쪽만 바꾸면 없는 좌석을 고르게 된다. */
class SeatLayoutTest {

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
  void namesSeatsByRowAndNumber(int index, String seatId) {
    assertThat(new SeatLayout(20_000).seat(index).id()).isEqualTo(seatId);
  }

  @Test
  void keepsRowAndNumberSeparately() {
    assertThat(new SeatLayout(700).seat(651)).isEqualTo(new Seat("AA-2", "AA", 2));
  }

  @Test
  void namesEverySeatOnce() {
    var layout = new SeatLayout(2_000);

    assertThat(IntStream.range(0, 2_000).mapToObj(i -> layout.seat(i).id()))
        .doesNotHaveDuplicates();
  }
}
