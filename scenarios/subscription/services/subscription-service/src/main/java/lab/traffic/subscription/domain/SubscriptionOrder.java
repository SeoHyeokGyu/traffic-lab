package lab.traffic.subscription.domain;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * 청약 신청 도메인 모델.
 *
 * <p>// TODO: Flyway 스키마 설계 후 JPA @Entity 매핑 및 Persistable 구현을 추가한다.
 */
public record SubscriptionOrder(
    UUID subscriptionId, UUID runId, String userId, long quantity, OffsetDateTime receivedAt) {}
