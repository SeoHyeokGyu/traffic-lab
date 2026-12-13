package lab.traffic.subscription.persistence;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** 정합성 검증(verify) 전용 집계 쿼리 저장소. */
@Repository
public class VerificationQueryRepository {

  private final JdbcClient jdbcClient;

  public VerificationQueryRepository(JdbcClient jdbcClient) {
    this.jdbcClient = jdbcClient;
  }

  // TODO: DB 에 저장된 청약 건수를 조회한다.
  public long countSaved(UUID runId) {
    return 0L;
  }

  // TODO: 중복 청약(동일 subscriptionId 또는 동일 사용자 다중 청약) 건수를 조회한다.
  public long countDuplicates(UUID runId) {
    return 0L;
  }

  // TODO: 마감 시각 이후 서버가 수신해 접수된 건수를 조회한다.
  public long countAfterDeadline(UUID runId) {
    return 0L;
  }

  // TODO: 배정 수량 총합을 조회한다.
  public long sumAllocatedShares(UUID runId) {
    return 0L;
  }
}
