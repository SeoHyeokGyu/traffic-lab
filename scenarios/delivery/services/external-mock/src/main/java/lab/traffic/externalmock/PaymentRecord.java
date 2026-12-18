package lab.traffic.externalmock;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 승인 기록 한 건(데이터 모델 §4.3). 메모리에만 둔다. */
final class PaymentRecord {

  private final UUID paymentId;
  private final UUID runId;
  private final UUID orderId;
  private final String idempotencyKey;
  private final int amount;
  private final OffsetDateTime approvedAt;
  private volatile PaymentStatus status;
  private volatile OffsetDateTime cancelledAt;

  /** 승인 한 건. */
  PaymentRecord(UUID paymentId, UUID runId, UUID orderId, String idempotencyKey, int amount) {
    this.paymentId = paymentId;
    this.runId = runId;
    this.orderId = orderId;
    this.idempotencyKey = idempotencyKey;
    this.amount = amount;
    this.approvedAt = OffsetDateTime.now();
    this.status = PaymentStatus.APPROVED;
  }

  /** 승인된 적이 없는데 무효 요청이 와서 기록만 남기는 경우(§4.2 "확인 작업"). */
  static PaymentRecord voided(UUID runId, String idempotencyKey) {
    return new PaymentRecord(runId, idempotencyKey);
  }

  private PaymentRecord(UUID runId, String idempotencyKey) {
    this.paymentId = UUID.randomUUID();
    this.runId = runId;
    this.orderId = parseOrderId(idempotencyKey);
    this.idempotencyKey = idempotencyKey;
    this.amount = 0;
    this.approvedAt = null;
    this.status = PaymentStatus.VOIDED;
  }

  // §5.3 빈칸 점검 #15: 모든 전략이 주문 ID 를 멱등키로 보낸다.
  private static UUID parseOrderId(String idempotencyKey) {
    try {
      return UUID.fromString(idempotencyKey);
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  synchronized void cancel() {
    if (status == PaymentStatus.APPROVED) {
      status = PaymentStatus.CANCELLED;
      cancelledAt = OffsetDateTime.now();
    }
  }

  UUID paymentId() {
    return paymentId;
  }

  UUID runId() {
    return runId;
  }

  PaymentStatus status() {
    return status;
  }

  PaymentRecordView toView() {
    return new PaymentRecordView(
        paymentId, orderId, idempotencyKey, amount, status.name(), approvedAt, cancelledAt);
  }
}
