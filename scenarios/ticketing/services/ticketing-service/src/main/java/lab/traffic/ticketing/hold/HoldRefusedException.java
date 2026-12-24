package lab.traffic.ticketing.hold;

import org.springframework.http.HttpStatus;

/** 요청을 받지 않는 응답. 상태 코드만으로는 거절과 경합 실패를 가를 수 없어 {@code code} 를 둔다(기능 명세 §5.1). */
final class HoldRefusedException extends RuntimeException {

  private final HttpStatus status;
  private final String code;

  private HoldRefusedException(HttpStatus status, String code, String message) {
    // 매진 뒤에는 거의 모든 요청이 거절이다. 스택 추적을 만드는 비용이 측정에 섞이지 않게 끈다.
    super(message, null, false, false);
    this.status = status;
    this.code = code;
  }

  static HoldRefusedException runIdRequired() {
    return new HoldRefusedException(
        HttpStatus.BAD_REQUEST, "RUN_ID_REQUIRED", "X-Run-Id 헤더에 실험 ID(uuid)가 있어야 한다");
  }

  static HoldRefusedException userIdRequired() {
    return new HoldRefusedException(
        HttpStatus.BAD_REQUEST, "USER_ID_REQUIRED", "본문에 userId 가 있어야 한다");
  }

  static HoldRefusedException runNotActive() {
    return new HoldRefusedException(HttpStatus.CONFLICT, "RUN_NOT_ACTIVE", "지금 요청을 받는 실험이 아니다");
  }

  static HoldRefusedException seatNotFound() {
    return new HoldRefusedException(HttpStatus.NOT_FOUND, "SEAT_NOT_FOUND", "없는 좌석이다");
  }

  static HoldRefusedException seatTaken() {
    return new HoldRefusedException(HttpStatus.CONFLICT, "SEAT_TAKEN", "이미 점유되었거나 판매된 좌석이다");
  }

  static HoldRefusedException soldOut() {
    return new HoldRefusedException(HttpStatus.CONFLICT, "SOLD_OUT", "모든 좌석이 판매되었다");
  }

  static HoldRefusedException lockTimeout() {
    return new HoldRefusedException(HttpStatus.CONFLICT, "LOCK_TIMEOUT", "락 대기 제한 시간을 넘겼다");
  }

  static HoldRefusedException holdNotFound() {
    return new HoldRefusedException(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "없는 점유다");
  }

  static HoldRefusedException holdExpired() {
    return new HoldRefusedException(HttpStatus.CONFLICT, "HOLD_EXPIRED", "점유 유지 시간이 지났다");
  }

  HttpStatus status() {
    return status;
  }

  String code() {
    return code;
  }
}
