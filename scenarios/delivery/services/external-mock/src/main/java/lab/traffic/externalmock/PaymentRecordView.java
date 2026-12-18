package lab.traffic.externalmock;

import java.time.OffsetDateTime;
import java.util.UUID;

/** {@code GET /internal/runs/{runId}/payments} 응답 한 건. delivery-service 가 이 모양 그대로 읽는다. */
record PaymentRecordView(
    UUID paymentId,
    UUID orderId,
    String idempotencyKey,
    int amount,
    String status,
    OffsetDateTime approvedAt,
    OffsetDateTime cancelledAt) {}
