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
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.Persistable;

@Entity
@Table(name = "subscription_round")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class SubscriptionRoundEntity implements Persistable<UUID> {

  @Id
  @Column(name = "run_id", nullable = false)
  private UUID runId;

  @Column(name = "total_shares", nullable = false)
  private long totalShares;

  @Column(name = "max_shares_per_user", nullable = false)
  private long maxSharesPerUser;

  @Column(name = "share_price", nullable = false)
  private long sharePrice;

  @Column(name = "deadline_at", nullable = false)
  private OffsetDateTime deadlineAt;

  @Column(name = "intake_strategy", nullable = false)
  private String intakeStrategy;

  @Column(name = "allocation_strategy", nullable = false)
  private String allocationStrategy;

  @Column(name = "created_at", nullable = false)
  private OffsetDateTime createdAt;

  // runId 를 PK 로 직접 지정하므로 Persistable 로 신규 여부를 알려 merge() 전 SELECT 를 방지한다.
  @Transient private boolean isNew = true;

  SubscriptionRoundEntity(
      UUID runId,
      long totalShares,
      long maxSharesPerUser,
      long sharePrice,
      OffsetDateTime deadlineAt,
      String intakeStrategy,
      String allocationStrategy,
      OffsetDateTime createdAt) {
    this.runId = runId;
    this.totalShares = totalShares;
    this.maxSharesPerUser = maxSharesPerUser;
    this.sharePrice = sharePrice;
    this.deadlineAt = deadlineAt;
    this.intakeStrategy = intakeStrategy;
    this.allocationStrategy = allocationStrategy;
    this.createdAt = createdAt;
  }

  @Override
  public UUID getId() {
    return runId;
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
