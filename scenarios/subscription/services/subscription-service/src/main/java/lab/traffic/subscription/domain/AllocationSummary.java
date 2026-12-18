package lab.traffic.subscription.domain;

import java.util.UUID;

/** 마감 후 배정 배치 및 환불액 계산 결과 요약. */
public record AllocationSummary(
    UUID runId, long totalApplicants, long totalAllocatedShares, long totalRefundAmount) {}
