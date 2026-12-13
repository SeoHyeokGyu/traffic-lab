package lab.traffic.subscription.internal;

import java.util.List;
import java.util.UUID;
import lab.traffic.contract.model.VerifyResult;
import lab.traffic.subscription.persistence.VerificationQueryRepository;
import org.springframework.stereotype.Component;

/** 5.2 정합성 검증 4종(유실 0, 중복 0, 마감 후 접수 0, 배정 합계 일치)을 실행한다. */
@Component
class SubscriptionVerifier {

  private final VerificationQueryRepository verificationQueryRepository;

  SubscriptionVerifier(VerificationQueryRepository verificationQueryRepository) {
    this.verificationQueryRepository = verificationQueryRepository;
  }

  // TODO: VerificationQueryRepository 집계 결과로 4개 검증식을 계산한다.
  VerifyResult verify(UUID runId) {
    return new VerifyResult(false, List.of(), List.of(), false);
  }
}
