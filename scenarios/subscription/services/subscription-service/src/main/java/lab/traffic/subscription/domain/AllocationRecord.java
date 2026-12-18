package lab.traffic.subscription.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 배정 및 환불액 계산 결과 레코드. */
public record AllocationRecord(
    UUID subscriptionId,
    UUID runId,
    String userId,
    long requestedQuantity,
    long allocatedShares,
    long depositAmount,
    long refundAmount,
    OffsetDateTime allocatedAt) {}
