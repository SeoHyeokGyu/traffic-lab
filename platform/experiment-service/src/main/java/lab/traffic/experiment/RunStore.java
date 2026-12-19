package lab.traffic.experiment;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lab.traffic.contract.model.EndReason;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunState;

/** 실험 상세와 상태 전이 기록을 남기는 곳. 운영은 platform-db(JdbcRunStore)다. */
interface RunStore {

  /** 실험 상세를 넣거나 덮어쓴다. */
  void save(RunDetail detail);

  void recordTransition(RunTransition transition);

  /** 상세와 전이를 함께 남긴다. 둘 중 하나만 남지 않게 한 트랜잭션으로 한다. */
  void saveWithTransition(RunDetail detail, RunTransition transition);

  /** 만든 순서대로 모든 실험. */
  List<RunDetail> findAll();

  List<RunTransition> findTransitions(UUID runId);

  /** 실험과 전이 기록을 지운다. */
  void delete(UUID runId);

  /**
   * @param from 처음 등록(QUEUED)이면 null
   * @param reason 종료 상태로 옮길 때만 있다
   */
  record RunTransition(
      UUID runId, RunState from, RunState to, OffsetDateTime occurredAt, EndReason reason) {}
}
