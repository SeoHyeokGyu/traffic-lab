package lab.traffic.subscription.persistence;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.OffsetDateTime;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

@Entity
@Table(name = "subscription_order")
@Getter
@Builder(access = AccessLevel.PACKAGE)
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class SubscriptionOrderEntity implements Persistable<UUID> {

  @Id
  @Column(name = "subscription_id", nullable = false)
  private UUID subscriptionId;

  @Column(name = "run_id", nullable = false)
  private UUID runId;

  @Column(name = "user_id", nullable = false)
  private String userId;

  @Column(name = "quantity", nullable = false)
  private long quantity;

  @Column(name = "deposit_amount", nullable = false)
  private long depositAmount;

  @Column(name = "received_at", nullable = false)
  private OffsetDateTime receivedAt;

  @Column(name = "persisted_at", nullable = false)
  private OffsetDateTime persistedAt;

  // 애플리케이션에서 UUID 를 미리 채워 저장하므로 Persistable 로 신규 여부를 직접 알려 불필요한 SELECT 를 막는다.
  @Transient @Builder.Default private boolean isNew = true;

  @Override
  public UUID getId() {
    return subscriptionId;
  }

  @Override
  public boolean isNew() {
    return isNew;
  }

  @PostPersist
  @PostLoad
  void markNotNew() {
    this.isNew = false;
  }
}
