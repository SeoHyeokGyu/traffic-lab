package lab.traffic.experiment;

import java.time.OffsetDateTime;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.RunSummary;

/**
 * 실행 이력의 조건(기능 명세 §4.4). null 이거나 빈 값은 조건이 없는 것이고, 여러 조건은 모두 맞아야 한다.
 *
 * @param from 등록 시각이 이 시각이거나 그 뒤
 * @param to 등록 시각이 이 시각보다 앞
 */
record RunFilter(
    String scenarioId, String strategyId, RunState state, OffsetDateTime from, OffsetDateTime to) {

  static final RunFilter NONE = new RunFilter(null, null, null, null, null);

  boolean matches(RunSummary run) {
    return (isEmpty(scenarioId) || scenarioId.equals(run.getScenarioId()))
        && (isEmpty(strategyId) || strategyId.equals(run.getStrategy().getStrategyId()))
        && (state == null || state == run.getState())
        && (from == null || !run.getCreatedAt().isBefore(from))
        && (to == null || run.getCreatedAt().isBefore(to));
  }

  private static boolean isEmpty(String value) {
    return value == null || value.isEmpty();
  }
}
