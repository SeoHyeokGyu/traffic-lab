package lab.traffic.delivery.payment;

import java.util.UUID;
import lab.traffic.delivery.domain.FailReason;

/** 결제 호출 한 번의 결과. 승인 여부가 확실한지, 모르는지(타임아웃)를 가른다(데이터 모델 §4.2). */
public sealed interface PaymentOutcome {

  record Approved(UUID paymentId) implements PaymentOutcome {}

  /** 503 이거나 연결을 거절해 승인되지 않은 것이 확실함. */
  record Rejected(FailReason reason) implements PaymentOutcome {}

  /** 타임아웃이나 응답 도중 연결 끊김으로 승인 여부를 모름. */
  record Unknown() implements PaymentOutcome {}
}
