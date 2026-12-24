package lab.traffic.ticketing.hold;

import java.util.UUID;
import java.util.function.Function;
import lab.traffic.ticketing.hold.PaymentService.PaidSeat;
import lab.traffic.ticketing.hold.SeatHoldService.HeldSeat;
import lab.traffic.ticketing.internal.Run;
import lab.traffic.ticketing.internal.RunLifecycle;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 부하 경로 API(기능 명세 §5.1). Gateway 가 {@code /ticketing} 을 떼고 넘긴다.
 *
 * <p>좌석 ID 는 실험마다 같으므로, 끝난 실험의 늦은 요청이 다음 실험의 좌석을 잡지 않게 {@code X-Run-Id} 를 꼭 받는다.
 */
@RestController
@RequiredArgsConstructor
class SeatController {

  static final String RUN_ID_HEADER = "X-Run-Id";

  record HoldRequest(String userId) {}

  /** 실패(5xx)에는 {@code code} 가 없다. */
  record ErrorResponse(String code, String message) {}

  private final RunLifecycle lifecycle;
  private final SeatHoldService holds;
  private final PaymentService payments;

  @PostMapping("/seats/{seatId}/hold")
  @ResponseStatus(HttpStatus.CREATED)
  HeldSeat hold(
      @RequestHeader(name = RUN_ID_HEADER, required = false) String runId,
      @PathVariable String seatId,
      @RequestBody(required = false) HoldRequest request) {
    return inRun(
        runId,
        run -> {
          if (request == null || request.userId() == null || request.userId().isBlank()) {
            throw HoldRefusedException.userIdRequired();
          }
          HeldSeat held = holds.hold(run, seatId, request.userId());
          run.countHoldResponse();
          return held;
        });
  }

  @PostMapping("/holds/{holdId}/payment")
  PaidSeat pay(
      @RequestHeader(name = RUN_ID_HEADER, required = false) String runId,
      @PathVariable String holdId) {
    return inRun(
        runId, run -> payments.pay(run, parseUuid(holdId, HoldRefusedException.holdNotFound())));
  }

  /** 실험이 요청을 받는 동안에만 처리한다. reset 과 verify 는 여기 들어온 요청이 모두 나갈 때까지 기다린다. */
  private <T> T inRun(String header, Function<Run, T> work) {
    UUID runId = parseUuid(header, HoldRefusedException.runIdRequired());
    Run run = lifecycle.enter(runId).orElseThrow(HoldRefusedException::runNotActive);
    try {
      return work.apply(run);
    } finally {
      run.leave();
    }
  }

  private static UUID parseUuid(String text, HoldRefusedException malformed) {
    try {
      UUID uuid = UUID.fromString(text == null ? "" : text);
      // UUID.fromString 은 "1-1-1-1-1" 같은 줄인 형식도 받는다.
      if (uuid.toString().equalsIgnoreCase(text)) {
        return uuid;
      }
    } catch (IllegalArgumentException e) {
      throw malformed;
    }
    throw malformed;
  }

  @ExceptionHandler
  ResponseEntity<ErrorResponse> refused(HoldRefusedException e) {
    return ResponseEntity.status(e.status()).body(new ErrorResponse(e.code(), e.getMessage()));
  }

  /** 커넥션 풀 대기 초과. 락 경합이 아니라 처리 능력을 넘은 것이므로 실패다(기능 명세 §5.1). */
  @ExceptionHandler
  ResponseEntity<ErrorResponse> noConnection(CannotCreateTransactionException e) {
    return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
        .body(new ErrorResponse(null, "DB 커넥션을 얻지 못했다"));
  }
}
