package lab.traffic.subscription.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import lab.traffic.contract.model.VerifyResult;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.persistence.VerificationQueryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SubscriptionVerifierTest {

  private VerificationQueryRepository repository;
  private SubscriptionVerifier verifier;
  private ActiveRunContext context;

  @BeforeEach
  void setUp() {
    repository = mock(VerificationQueryRepository.class);
    verifier = new SubscriptionVerifier(repository);
    context =
        new ActiveRunContext(
            UUID.randomUUID(),
            "direct-db",
            "single-batch",
            1000L,
            100L,
            10_000L,
            OffsetDateTime.now().plusSeconds(60),
            10L,
            3,
            100,
            100,
            100L,
            100,
            4);
    when(repository.countSaved(any())).thenReturn(0L);
    when(repository.countDuplicateUsers(any())).thenReturn(0L);
    when(repository.countAfterDeadline(any(), any())).thenReturn(0L);
    when(repository.sumRequestedQuantity(any())).thenReturn(0L);
    when(repository.sumAllocatedShares(any())).thenReturn(0L);
    when(repository.countAllocatedExceedingRequested(any())).thenReturn(0L);
    when(repository.countRefundDepositMismatches(any(), anyLong())).thenReturn(0L);
    when(repository.countUnallocatedSubscriptions(any())).thenReturn(0L);
  }

  @Test
  void allSevenChecksPassWhenNoViolationsExist() {
    context.incrementAccepted();
    when(repository.countSaved(context.getRunId())).thenReturn(1L);
    when(repository.sumRequestedQuantity(context.getRunId())).thenReturn(50L);
    when(repository.sumAllocatedShares(context.getRunId())).thenReturn(50L);

    VerifyResult result = verifier.verify(context);

    assertThat(result.getPassed()).isTrue();
    assertThat(result.getChecks()).hasSize(7);
    assertThat(result.getChecks()).allMatch(check -> Boolean.TRUE.equals(check.getPassed()));
    assertThat(result.getMismatches()).isEmpty();
    assertThat(result.getMismatchesTruncated()).isFalse();
  }

  @Test
  void allocatedExceedingRequestedFailsCheckAndRecordsMismatch() {
    when(repository.countAllocatedExceedingRequested(context.getRunId())).thenReturn(1L);
    when(repository.findAllocatedExceedingRequestedSamples(context.getRunId(), 100))
        .thenReturn(List.of("user-1 (allocated=120, requested=100)"));

    VerifyResult result = verifier.verify(context);

    assertThat(result.getPassed()).isFalse();
    assertThat(result.getChecks())
        .filteredOn(c -> "allocatedNotExceedRequested".equals(c.getId()))
        .singleElement()
        .satisfies(
            c -> {
              assertThat(c.getPassed()).isFalse();
              assertThat(c.getMismatchCount()).isEqualTo(1);
            });
    assertThat(result.getMismatches())
        .extracting("checkId")
        .containsExactly("allocatedNotExceedRequested");
  }

  @Test
  void refundDepositMismatchFailsCheckAndRecordsMismatch() {
    when(repository.countRefundDepositMismatches(context.getRunId(), 10_000L)).thenReturn(1L);
    when(repository.findRefundDepositMismatchSamples(context.getRunId(), 10_000L, 100))
        .thenReturn(List.of("user-2 (refund=0, allocatedAmount=50000, deposit=100000)"));

    VerifyResult result = verifier.verify(context);

    assertThat(result.getPassed()).isFalse();
    assertThat(result.getChecks())
        .filteredOn(c -> "refundAndAllocatedEqualsDeposit".equals(c.getId()))
        .singleElement()
        .satisfies(c -> assertThat(c.getPassed()).isFalse());
    assertThat(result.getMismatches())
        .extracting("checkId")
        .containsExactly("refundAndAllocatedEqualsDeposit");
  }

  @Test
  void unallocatedSubscriptionFailsCheckAndRecordsMismatch() {
    when(repository.countUnallocatedSubscriptions(context.getRunId())).thenReturn(2L);
    when(repository.findUnallocatedSubscriptionSamples(context.getRunId(), 100))
        .thenReturn(List.of("user-3", "user-4"));

    VerifyResult result = verifier.verify(context);

    assertThat(result.getPassed()).isFalse();
    assertThat(result.getChecks())
        .filteredOn(c -> "noUnallocatedSubscriptions".equals(c.getId()))
        .singleElement()
        .satisfies(
            c -> {
              assertThat(c.getPassed()).isFalse();
              assertThat(c.getMismatchCount()).isEqualTo(2);
            });
    assertThat(result.getMismatches()).hasSize(2);
  }

  @Test
  void truncatesMismatchesAtOneHundred() {
    when(repository.countUnallocatedSubscriptions(context.getRunId())).thenReturn(120L);
    List<String> hundredSamples = IntStream.range(0, 100).mapToObj(i -> "user-" + i).toList();
    when(repository.findUnallocatedSubscriptionSamples(any(), anyInt())).thenReturn(hundredSamples);

    VerifyResult result = verifier.verify(context);

    assertThat(result.getPassed()).isFalse();
    assertThat(result.getMismatches()).hasSize(100);
    assertThat(result.getMismatchesTruncated()).isTrue();
  }

  @Test
  void firstFourChecksFailAndRecordMismatchesAndTruncateWhenFull() {
    context.incrementAccepted();
    when(repository.countSaved(context.getRunId())).thenReturn(0L);
    when(repository.countDuplicateUsers(context.getRunId())).thenReturn(2L);
    when(repository.countAfterDeadline(any(), any())).thenReturn(3L);
    when(repository.findAfterDeadlineSamples(any(), any(), anyInt()))
        .thenReturn(List.of("u-late-1", "u-late-2"));
    when(repository.sumRequestedQuantity(context.getRunId())).thenReturn(50L);
    when(repository.sumAllocatedShares(context.getRunId())).thenReturn(10L);

    VerifyResult result = verifier.verify(context);

    assertThat(result.getPassed()).isFalse();
    assertThat(result.getMismatches())
        .extracting("checkId")
        .contains(
            "noLostSubscriptions",
            "noDuplicateSubscriptions",
            "noAfterDeadlineAccepted",
            "allocationSumMatches");
    assertThat(result.getMismatchesTruncated()).isTrue();

    // 이미 100건 이상 불일치가 누적된 뒤 추가 위반 시 100건 유지 및 truncated=true 분기
    when(repository.countAfterDeadline(any(), any())).thenReturn(100L);
    when(repository.findAfterDeadlineSamples(any(), any(), anyInt()))
        .thenReturn(IntStream.range(0, 98).mapToObj(i -> "u-" + i).toList());
    when(repository.countAllocatedExceedingRequested(context.getRunId())).thenReturn(1L);

    VerifyResult fullResult = verifier.verify(context);

    assertThat(fullResult.getMismatches()).hasSize(100);
    assertThat(fullResult.getMismatchesTruncated()).isTrue();
  }

  @Test
  void isolatesEachOfFirstFourChecksAndHandlesExcessSamplesReturned() {
    // 1. noLostSubscriptions 단독 실패
    context.incrementAccepted();
    VerifyResult lostOnly = verifier.verify(context);
    assertThat(lostOnly.getPassed()).isFalse();

    // 2. noDuplicateSubscriptions 단독 실패
    when(repository.countSaved(context.getRunId())).thenReturn(1L);
    when(repository.countDuplicateUsers(context.getRunId())).thenReturn(1L);
    VerifyResult dupOnly = verifier.verify(context);
    assertThat(dupOnly.getPassed()).isFalse();

    // 3. noAfterDeadlineAccepted 단독 실패 (요청 수보다 많은 샘플이 반환돼 MAX_MISMATCHES 도달)
    when(repository.countDuplicateUsers(context.getRunId())).thenReturn(0L);
    when(repository.countAfterDeadline(any(), any())).thenReturn(105L);
    when(repository.findAfterDeadlineSamples(any(), any(), anyInt()))
        .thenReturn(IntStream.range(0, 105).mapToObj(i -> "late-" + i).toList());
    VerifyResult lateOnly = verifier.verify(context);
    assertThat(lateOnly.getPassed()).isFalse();
    assertThat(lateOnly.getMismatches()).hasSize(100);
    assertThat(lateOnly.getMismatchesTruncated()).isTrue();

    // 4. allocationSumMatches 단독 실패
    when(repository.countAfterDeadline(any(), any())).thenReturn(0L);
    when(repository.sumRequestedQuantity(context.getRunId())).thenReturn(50L);
    when(repository.sumAllocatedShares(context.getRunId())).thenReturn(40L);
    VerifyResult allocSumOnly = verifier.verify(context);
    assertThat(allocSumOnly.getPassed()).isFalse();
  }
}
