package lab.traffic.subscription.persistence;

import java.util.List;
import java.util.UUID;
import lab.traffic.subscription.domain.SubscriptionOrder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * 청약 데이터 저장소.
 *
 * <p>단건 접수·회차 관리는 JPA 리포지토리와 함께 사용하고, 대량 배치 INSERT(ON CONFLICT DO NOTHING)·배정 UPDATE·reset 정리는
 * JdbcClient 로 직접 제어한다(결정 016).
 */
@Repository
public class SubscriptionRepository {

  private final JdbcClient jdbcClient;

  public SubscriptionRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  // TODO: JPA Repository 또는 단건 INSERT 로 구현한다.
  public void save(SubscriptionOrder order) {}

  // TODO: JdbcClient / JDBC batch 로 ON CONFLICT DO NOTHING 배치 INSERT 를 구현한다.
  public void saveBatch(List<SubscriptionOrder> orders) {}

  // TODO: 해당 runId 의 청약·배정 데이터를 정리한다.
  public void deleteByRunId(UUID runId) {}
}
