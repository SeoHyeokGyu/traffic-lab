package lab.traffic.externalmock;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 모의 결제 API(데이터 모델 §4.3, 5.3 내부, 시나리오 계약 아님). 기록은 DB 가 아니라 메모리에 둔다.
 *
 * <p>{@code POST /payments}에는 runId 가 없다. 어느 실험의 기록인지는 {@code DELETE
 * /internal/runs/{runId}}(delivery-service 가 prepare · reset 때마다 부른다)가 알려주는 "지금 실험"을 쓴다 — 플랫폼이 실험을
 * 한 번에 하나만 돌리기 때문에 가능하다(계약 문서 §2).
 */
@RestController
class PaymentController {

  private final AtomicReference<UUID> currentRunId = new AtomicReference<>();
  private final Map<String, PaymentRecord> records = new ConcurrentHashMap<>();
  private final AtomicInteger errorRatePercent = new AtomicInteger(0);

  @PostMapping("/payments")
  ResponseEntity<?> approve(
      @RequestHeader("Idempotency-Key") String idempotencyKey,
      @RequestBody ApproveRequest request) {
    var existing = records.get(idempotencyKey);
    if (existing != null) {
      return respondForExisting(existing);
    }
    if (shouldFail()) {
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
          .body(new ErrorBody("PAYMENT_UNAVAILABLE", "일시 장애"));
    }
    var fresh =
        new PaymentRecord(
            UUID.randomUUID(),
            currentRunId.get(),
            request.orderId(),
            idempotencyKey,
            request.amount());
    var winner = records.putIfAbsent(idempotencyKey, fresh);
    if (winner != null) {
      // 레이스에서 졌다(동시에 같은 키가 두 번 옴). 이긴 쪽 결과를 그대로 돌려준다.
      return respondForExisting(winner);
    }
    return ResponseEntity.status(HttpStatus.CREATED).body(new ApproveResponse(fresh.paymentId()));
  }

  private ResponseEntity<?> respondForExisting(PaymentRecord record) {
    if (record.status() == PaymentStatus.VOIDED) {
      return ResponseEntity.status(HttpStatus.CONFLICT)
          .body(new ErrorBody("PAYMENT_VOIDED", "이미 무효 처리됨"));
    }
    return ResponseEntity.ok(new ApproveResponse(record.paymentId()));
  }

  @PostMapping("/payments/{idempotencyKey}/void")
  ResponseEntity<VoidResponse> voidOrCancel(@PathVariable String idempotencyKey) {
    var record = records.get(idempotencyKey);
    if (record == null) {
      // 레이스: 이 사이 approve 가 먼저 기록을 만들었을 수 있다. putIfAbsent 의 반환값(이긴 쪽 기록)을 반드시 봐야 한다 —
      // 그냥 false 를 돌려주면 실제로는 승인된 주문을 호출자(확인 작업)가 실패로 기록하게 된다.
      var winner =
          records.putIfAbsent(
              idempotencyKey, PaymentRecord.voided(currentRunId.get(), idempotencyKey));
      if (winner == null) {
        return ResponseEntity.ok(new VoidResponse(false));
      }
      record = winner;
    }
    record.cancel();
    return ResponseEntity.ok(new VoidResponse(record.status() != PaymentStatus.VOIDED));
  }

  @GetMapping("/internal/runs/{runId}/payments")
  List<PaymentRecordView> list(@PathVariable UUID runId) {
    return records.values().stream()
        .filter(r -> runId.equals(r.runId()))
        .map(PaymentRecord::toView)
        .toList();
  }

  /**
   * {@code prepare}·{@code reset}이 부른다. 남은 기록을 지우고, 이 runId 를 "지금 실험"으로 삼는다. 이전 실험이 장애가 걸린 채로 비정상
   * 종료(abort·kill switch)됐을 수 있어 실패율도 함께 0으로 되돌린다 — 그렇지 않으면 다음 실험에 장애가 새어 들어간다.
   */
  @DeleteMapping("/internal/runs/{runId}")
  ResponseEntity<Void> resetRun(@PathVariable UUID runId) {
    records.values().removeIf(r -> runId.equals(r.runId()));
    currentRunId.set(runId);
    errorRatePercent.set(0);
    return ResponseEntity.noContent().build();
  }

  @PutMapping("/internal/fault")
  ResponseEntity<Void> applyFault(@RequestBody FaultRequest request) {
    errorRatePercent.set(request.errorRatePercent());
    return ResponseEntity.noContent().build();
  }

  @DeleteMapping("/internal/fault")
  ResponseEntity<Void> clearFault() {
    errorRatePercent.set(0);
    return ResponseEntity.noContent().build();
  }

  private boolean shouldFail() {
    var rate = errorRatePercent.get();
    return rate > 0 && ThreadLocalRandom.current().nextInt(100) < rate;
  }

  record ApproveRequest(UUID orderId, int amount) {}

  record ApproveResponse(UUID paymentId) {}

  record VoidResponse(boolean wasApproved) {}

  record FaultRequest(UUID runId, int errorRatePercent) {}

  record ErrorBody(String code, String message) {}
}
