package lab.traffic.delivery.domain;

/** 데이터 모델 §4.2 주문 상태. */
public enum OrderStatus {
  PENDING,
  PAYMENT_UNKNOWN,
  COMPLETED,
  FAILED
}
