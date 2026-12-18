package lab.traffic.subscription.internal;

import java.util.ArrayList;
import java.util.List;
import lab.traffic.contract.model.Mismatch;
import lab.traffic.contract.model.VerificationCheckResult;
import lab.traffic.contract.model.VerifyResult;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.persistence.VerificationQueryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 5.2 정합성 검증 4종(유실 0, 중복 0, 마감 후 접수 0, 배정 합계 일치)을 실행한다.
 *
 * <p>계약(contract.yaml) 상 불일치 예시는 최대 100건까지만 반환하고 초과 여부는 {@code mismatchesTruncated} 로 표시한다.
 */
@Component
@RequiredArgsConstructor
class SubscriptionVerifier {

  private static final int MAX_MISMATCHES = 100;

  private final VerificationQueryRepository verificationQueryRepository;

  VerifyResult verify(ActiveRunContext context) {
    var runId = context.getRunId();
    long acceptedResponses = context.acceptedCount();
    long savedCount = verificationQueryRepository.countSaved(runId);
    long duplicateUsers = verificationQueryRepository.countDuplicateUsers(runId);
    long afterDeadline =
        verificationQueryRepository.countAfterDeadline(runId, context.getDeadlineAt());
    long requestedSum = verificationQueryRepository.sumRequestedQuantity(runId);
    long expectedAllocated = Math.min(context.getTotalShares(), requestedSum);
    long actualAllocated = verificationQueryRepository.sumAllocatedShares(runId);

    List<Mismatch> mismatches = new ArrayList<>();
    boolean truncated = false;

    long lossDiff = Math.abs(acceptedResponses - savedCount);
    boolean noLoss = lossDiff == 0;
    if (!noLoss) {
      mismatches.add(
          new Mismatch(
              "noLostSubscriptions",
              "접수 성공 응답 수(" + acceptedResponses + ")와 DB 저장 수(" + savedCount + ")가 다릅니다."));
    }

    boolean noDuplicates = duplicateUsers == 0;
    if (!noDuplicates) {
      mismatches.add(
          new Mismatch("noDuplicateSubscriptions", "중복 저장된 사용자 청약 건수: " + duplicateUsers));
    }

    boolean noAfterDeadline = afterDeadline == 0;
    if (!noAfterDeadline) {
      List<String> samples =
          verificationQueryRepository.findAfterDeadlineSamples(
              runId, context.getDeadlineAt(), MAX_MISMATCHES);
      for (String sample : samples) {
        if (mismatches.size() >= MAX_MISMATCHES) {
          truncated = true;
          break;
        }
        mismatches.add(new Mismatch("noAfterDeadlineAccepted", "마감 후 접수: " + sample));
      }
      if (afterDeadline > samples.size()) {
        truncated = true;
      }
    }

    long allocationDiff = Math.abs(expectedAllocated - actualAllocated);
    boolean allocationMatches = allocationDiff == 0;
    if (!allocationMatches && mismatches.size() < MAX_MISMATCHES) {
      mismatches.add(
          new Mismatch(
              "allocationSumMatches",
              "기대 배정 합계(" + expectedAllocated + ")와 실제 배정 합계(" + actualAllocated + ")가 다릅니다."));
    }

    List<VerificationCheckResult> checks =
        List.of(
            new VerificationCheckResult("noLostSubscriptions", noLoss, toCount(lossDiff))
                .expected(String.valueOf(acceptedResponses))
                .actual(String.valueOf(savedCount)),
            new VerificationCheckResult(
                    "noDuplicateSubscriptions", noDuplicates, toCount(duplicateUsers))
                .expected("0")
                .actual(String.valueOf(duplicateUsers)),
            new VerificationCheckResult(
                    "noAfterDeadlineAccepted", noAfterDeadline, toCount(afterDeadline))
                .expected("0")
                .actual(String.valueOf(afterDeadline)),
            new VerificationCheckResult(
                    "allocationSumMatches", allocationMatches, toCount(allocationDiff))
                .expected(String.valueOf(expectedAllocated))
                .actual(String.valueOf(actualAllocated)));

    boolean passed = noLoss && noDuplicates && noAfterDeadline && allocationMatches;
    return new VerifyResult(passed, checks, mismatches, truncated);
  }

  private static int toCount(long value) {
    return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, value));
  }
}
