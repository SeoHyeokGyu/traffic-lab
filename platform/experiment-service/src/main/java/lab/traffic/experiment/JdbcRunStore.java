package lab.traffic.experiment;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lab.traffic.contract.model.EndReason;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunState;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * platform-db 의 experiment_run · run_state_transition (결정 016: Flyway + JdbcClient). 상세는 계약 모델
 * RunDetail 을 JSON 으로 둔다. 계약이 바뀌어도 테이블을 고치지 않고, 목록에 쓰는 값만 컬럼으로 뺀다.
 */
@Repository
class JdbcRunStore implements RunStore {

  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final TransactionTemplate transaction;

  JdbcRunStore(JdbcClient jdbc, JsonMapper json, PlatformTransactionManager transactionManager) {
    this.jdbc = jdbc;
    this.json = json;
    this.transaction = new TransactionTemplate(transactionManager);
  }

  @Override
  public void saveWithTransition(RunDetail detail, RunTransition transition) {
    transaction.executeWithoutResult(
        status -> {
          save(detail);
          recordTransition(transition);
        });
  }

  @Override
  public void save(RunDetail detail) {
    jdbc.sql(
            """
            insert into experiment_run
                (run_id, batch_id, scenario_id, state, created_at, updated_at, detail)
            values (:runId, :batchId, :scenarioId, :state, :createdAt, :updatedAt, cast(:detail as jsonb))
            on conflict (run_id) do update
                set state = excluded.state, updated_at = excluded.updated_at, detail = excluded.detail
            """)
        .param("runId", detail.getRunId())
        .param("batchId", detail.getBatchId())
        .param("scenarioId", detail.getScenarioId())
        .param("state", detail.getState().getValue())
        .param("createdAt", detail.getCreatedAt())
        .param("updatedAt", OffsetDateTime.now())
        .param("detail", json.writeValueAsString(detail))
        .update();
  }

  @Override
  public void recordTransition(RunTransition transition) {
    EndReason reason = transition.reason();
    jdbc.sql(
            """
            insert into run_state_transition
                (run_id, from_state, to_state, occurred_at, reason_code, reason_message)
            values (:runId, :fromState, :toState, :occurredAt, :reasonCode, :reasonMessage)
            """)
        .param("runId", transition.runId())
        .param("fromState", transition.from() == null ? null : transition.from().getValue())
        .param("toState", transition.to().getValue())
        .param("occurredAt", transition.occurredAt())
        .param("reasonCode", reason == null ? null : reason.getCode().getValue())
        .param("reasonMessage", reason == null ? null : reason.getMessage())
        .update();
  }

  @Override
  public List<RunDetail> findAll() {
    return jdbc.sql("select detail::text from experiment_run order by created_at")
        .query((rs, rowNum) -> json.readValue(rs.getString(1), RunDetail.class))
        .list();
  }

  @Override
  public List<RunTransition> findTransitions(UUID runId) {
    return jdbc.sql(
            """
            select from_state, to_state, occurred_at, reason_code, reason_message
            from run_state_transition where run_id = :runId order by id
            """)
        .param("runId", runId)
        .query(
            (rs, rowNum) -> {
              String from = rs.getString("from_state");
              String code = rs.getString("reason_code");
              return new RunTransition(
                  runId,
                  from == null ? null : RunState.fromValue(from),
                  RunState.fromValue(rs.getString("to_state")),
                  rs.getObject("occurred_at", OffsetDateTime.class),
                  code == null
                      ? null
                      : new EndReason(EndReason.CodeEnum.fromValue(code))
                          .message(rs.getString("reason_message")));
            })
        .list();
  }

  @Override
  public void delete(UUID runId) {
    jdbc.sql("delete from experiment_run where run_id = :runId").param("runId", runId).update();
  }
}
