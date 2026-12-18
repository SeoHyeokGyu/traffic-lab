package lab.traffic.delivery.domain;

/** 데이터 모델 §4.2 {@code fail_reason}. */
public enum FailReason {
  PAYMENT_ERROR,
  PAYMENT_TIMEOUT,
  CONNECTION_FAILED,
  CIRCUIT_OPEN,
  BULKHEAD_FULL,
  LATE_APPROVAL_CANCELLED,
  /** 재시도가 이 주문을 다시 승인하려 했지만, 확인 작업이 먼저 무효(VOIDED) 처리했다(409 PAYMENT_VOIDED). */
  PAYMENT_VOIDED
}
