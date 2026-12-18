package lab.traffic.subscription.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 청약 신청 도메인 모델. */
public record SubscriptionOrder(
    UUID subscriptionId,
    UUID runId,
    String userId,
    long quantity,
    long depositAmount,
    OffsetDateTime receivedAt) {}
