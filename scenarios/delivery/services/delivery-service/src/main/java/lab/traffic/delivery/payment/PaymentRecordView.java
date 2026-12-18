package lab.traffic.delivery.payment;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * {@code external-mock}의 {@code GET /internal/runs/{runId}/payments} 응답 한 건(데이터 모델 §4.3). {@code
 * status}는 {@code APPROVED}, {@code CANCELLED}, {@code VOIDED} 중 하나다.
 */
public record PaymentRecordView(
    UUID paymentId,
    UUID orderId,
    String idempotencyKey,
    int amount,
    String status,
    OffsetDateTime approvedAt,
    OffsetDateTime cancelledAt) {}
