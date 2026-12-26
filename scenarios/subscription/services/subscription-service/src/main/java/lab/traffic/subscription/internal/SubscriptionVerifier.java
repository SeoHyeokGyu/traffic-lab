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
 * 5.2 정합성 검증 7종(유실 0, 중복 0, 마감 후 접수 0, 배정 합계 일치, 배정≤청약, 환불+배정=증거금, 미배정 0)을 실행한다.
 *
 * <p>계약(contract.yaml) 상 불일치 예시는 최대 100건까지만 반환하고 초과 여부는 {@code mismatchesTruncated} 로 표시한다.
 */
@Component
@RequiredArgsConstructor
class SubscriptionVerifier {

  private static final int MAX_MISMATCHES = 100;

  private final VerificationQueryRepository verificationQueryRepository;

  /** 7종 불변식을 순서대로 검증하고 불일치 예시(최대 100건)를 수집한다. */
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
    long allocatedExceeding = verificationQueryRepository.countAllocatedExceedingRequested(runId);
    long refundDepositMismatches =
        verificationQueryRepository.countRefundDepositMismatches(runId, context.getSharePrice());
    long unallocatedCount = verificationQueryRepository.countUnallocatedSubscriptions(runId);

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
      truncated |=
          appendSamples(
              mismatches,
              "noAfterDeadlineAccepted",
              "마감 후 접수: ",
              afterDeadline,
              remaining ->
                  verificationQueryRepository.findAfterDeadlineSamples(
                      runId, context.getDeadlineAt(), remaining));
    }

    long allocationDiff = Math.abs(expectedAllocated - actualAllocated);
    boolean allocationMatches = allocationDiff == 0;
    if (!allocationMatches) {
      if (mismatches.size() < MAX_MISMATCHES) {
        mismatches.add(
            new Mismatch(
                "allocationSumMatches",
                "기대 배정 합계(" + expectedAllocated + ")와 실제 배정 합계(" + actualAllocated + ")가 다릅니다."));
      } else {
        truncated = true;
      }
    }

    boolean allocatedWithinRequested = allocatedExceeding == 0;
    if (!allocatedWithinRequested) {
      truncated |=
          appendSamples(
              mismatches,
              "allocatedNotExceedRequested",
              "청약 수량 초과 배정: ",
              allocatedExceeding,
              remaining ->
                  verificationQueryRepository.findAllocatedExceedingRequestedSamples(
                      runId, remaining));
    }

    boolean refundMatchesDeposit = refundDepositMismatches == 0;
    if (!refundMatchesDeposit) {
      truncated |=
          appendSamples(
              mismatches,
              "refundAndAllocatedEqualsDeposit",
              "환불+배정 금액과 증거금 불일치: ",
              refundDepositMismatches,
              remaining ->
                  verificationQueryRepository.findRefundDepositMismatchSamples(
                      runId, context.getSharePrice(), remaining));
    }

    boolean allAllocated = unallocatedCount == 0;
    if (!allAllocated) {
      truncated |=
          appendSamples(
              mismatches,
              "noUnallocatedSubscriptions",
              "배정/환불 미계산 청약: ",
              unallocatedCount,
              remaining ->
                  verificationQueryRepository.findUnallocatedSubscriptionSamples(runId, remaining));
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
                .actual(String.valueOf(actualAllocated)),
            new VerificationCheckResult(
                    "allocatedNotExceedRequested",
                    allocatedWithinRequested,
                    toCount(allocatedExceeding))
                .expected("0")
                .actual(String.valueOf(allocatedExceeding)),
            new VerificationCheckResult(
                    "refundAndAllocatedEqualsDeposit",
                    refundMatchesDeposit,
                    toCount(refundDepositMismatches))
                .expected("0")
                .actual(String.valueOf(refundDepositMismatches)),
            new VerificationCheckResult(
                    "noUnallocatedSubscriptions", allAllocated, toCount(unallocatedCount))
                .expected("0")
                .actual(String.valueOf(unallocatedCount)));

    boolean passed =
        noLoss
            && noDuplicates
            && noAfterDeadline
            && allocationMatches
            && allocatedWithinRequested
            && refundMatchesDeposit
            && allAllocated;
    return new VerifyResult(passed, checks, mismatches, truncated);
  }

  /** 남은 슬롯(MAX_MISMATCHES) 안에서 불일치 샘플을 채우고 초과 여부를 반환한다. */
  private boolean appendSamples(
      List<Mismatch> mismatches,
      String checkId,
      String prefix,
      long totalCount,
      java.util.function.IntFunction<List<String>> sampleFetcher) {
    int remaining = MAX_MISMATCHES - mismatches.size();
    if (remaining <= 0) {
      return true;
    }
    List<String> samples = sampleFetcher.apply(remaining);
    for (String sample : samples) {
      if (mismatches.size() >= MAX_MISMATCHES) {
        return true;
      }
      mismatches.add(new Mismatch(checkId, prefix + sample));
    }
    return totalCount > samples.size();
  }

  private static int toCount(long value) {
    return (int) Math.min(Integer.MAX_VALUE, Math.max(0L, value));
  }
}
