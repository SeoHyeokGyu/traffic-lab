package lab.traffic.delivery.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/** 데이터 모델 §4.2 {@code orders} 행 한 건 (읽기용). */
public record Order(
    UUID orderId,
    UUID runId,
    String userId,
    String storeId,
    int amount,
    OrderStatus status,
    FailReason failReason,
    int paymentAttempts,
    UUID paymentId,
    OffsetDateTime createdAt,
    OffsetDateTime paymentFinishedAt,
    OffsetDateTime completedAt,
    OffsetDateTime failedAt,
    int reconcileAttempts,
    OffsetDateTime reconciledAt) {}
