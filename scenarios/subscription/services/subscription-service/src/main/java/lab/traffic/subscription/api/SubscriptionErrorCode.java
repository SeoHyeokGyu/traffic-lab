package lab.traffic.subscription.api;

/** 가상 사용자 시나리오의 응답 분류에 쓰이는 청약 거절 사유 코드. */
public enum SubscriptionErrorCode {
  DEADLINE_PASSED,
  LIMIT_EXCEEDED,
  DUPLICATE_USER
}
