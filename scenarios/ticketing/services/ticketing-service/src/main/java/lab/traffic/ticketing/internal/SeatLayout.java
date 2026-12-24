package lab.traffic.ticketing.internal;

/**
 * 좌석 배치. 한 열에 25석이고 열 이름은 A ~ Z, AA, AB, ... 다(기능 명세 §5.1). 부하 모듈도 같은 규칙으로 좌석을 고르지만 서비스를 참조할 수 없어,
 * 두 모듈의 테스트가 같은 예를 확인한다.
 */
record SeatLayout(int seatCount) {

  static final int SEATS_PER_ROW = 25;

  record Seat(String id, String row, int number) {}

  /** 앞에서부터 {@code index}(0부터)번째 좌석. */
  Seat seat(int index) {
    String row = rowLabel(index / SEATS_PER_ROW);
    int number = index % SEATS_PER_ROW + 1;
    return new Seat(row + "-" + number, row, number);
  }

  static String rowLabel(int rowIndex) {
    StringBuilder label = new StringBuilder();
    for (int rest = rowIndex; rest >= 0; rest = rest / 26 - 1) {
      label.insert(0, (char) ('A' + rest % 26));
    }
    return label.toString();
  }
}
