package lab.traffic.experiment;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.MetricDefinition;
import lab.traffic.contract.model.StrategySelection;
import lombok.extern.slf4j.Slf4j;

/**
 * 대상 서비스가 내보내는 시나리오 지표 하나를 Prometheus 에서 읽는 식.
 *
 * <p>계약(manifest)에는 지표 종류와 백분위가 없어 이름 · 단위 · id 로 정한다. 맞지 않는 지표가 생기면 manifest 에 조회식을 더한다.
 *
 * @param live 부하 중의 값. 1초 지표에 붙인다
 * @param settled 끝난 뒤 실험 전체의 값. 요약에 쓴다
 */
@Slf4j
record ServerMetricQuery(String id, Kind kind, String live, String settled) {

  enum Kind {
    /** 카운터의 초당 값. settled 는 누적값이라 부하를 준 시간으로 나눠야 한다. */
    RATE,
    /** 카운터의 누적값. */
    TOTAL,
    /** 타이머의 백분위(ms). */
    PERCENTILE,
    /** 그때의 값. 요약은 실험 중의 최댓값이다. */
    GAUGE
  }

  /** {@code waitP95} 처럼 id 끝에 백분위를 적는다. */
  private static final Pattern PERCENTILE_ID = Pattern.compile("P(\\d+)$");

  /** 고른 전략과 다른 축의 고정 전략에서 나오는 SERVER 지표만 고른다. */
  static List<ServerMetricQuery> of(Manifest manifest, StrategySelection selected, UUID runId) {
    if (manifest.getMetrics() == null) {
      return List.of();
    }
    Set<String> strategies = strategiesInUse(manifest, selected);
    List<ServerMetricQuery> queries = new ArrayList<>();
    for (MetricDefinition metric : manifest.getMetrics()) {
      List<String> appliesTo = metric.getAppliesTo();
      boolean applies =
          appliesTo == null
              || appliesTo.isEmpty()
              || appliesTo.stream().anyMatch(strategies::contains);
      if (metric.getSource() != MetricDefinition.SourceEnum.SERVER || !applies) {
        continue;
      }
      of(metric, runId)
          .ifPresentOrElse(
              queries::add,
              () ->
                  log.warn(
                      "scenario {}: cannot tell how to read server metric {} ({}, {})",
                      manifest.getScenarioId(),
                      metric.getId(),
                      metric.getPrometheusName(),
                      metric.getUnit()));
    }
    return List.copyOf(queries);
  }

  private static Set<String> strategiesInUse(Manifest manifest, StrategySelection selected) {
    Set<String> strategies = new HashSet<>();
    strategies.add(selected.getStrategyId());
    if (manifest.getAxes() != null) {
      manifest.getAxes().stream()
          .filter(axis -> !selected.getAxisId().equals(axis.getId()))
          .forEach(axis -> strategies.add(axis.getFixedStrategyId()));
    }
    return strategies;
  }

  private static Optional<ServerMetricQuery> of(MetricDefinition metric, UUID runId) {
    String id = metric.getId();
    String name = metric.getPrometheusName();
    String unit = metric.getUnit() == null ? "" : metric.getUnit();
    if (name == null || name.isBlank()) {
      return Optional.empty();
    }
    String run = "{run_id=\"" + runId + "\"}";
    if (name.endsWith("_total")) {
      String sum = "sum(" + name + run + ")";
      return Optional.of(
          unit.endsWith("/초")
              ? new ServerMetricQuery(id, Kind.RATE, "sum(rate(" + name + run + "[1m]))", sum)
              : new ServerMetricQuery(id, Kind.TOTAL, sum, sum));
    }
    if (name.endsWith("_seconds") && unit.equals("ms")) {
      Matcher percentile = PERCENTILE_ID.matcher(id);
      if (!percentile.find()) {
        return Optional.empty();
      }
      String quantile = "1000 * histogram_quantile(0." + percentile.group(1) + ", sum by (le) (";
      String buckets = name + "_bucket" + run;
      return Optional.of(
          new ServerMetricQuery(
              id,
              Kind.PERCENTILE,
              quantile + "rate(" + buckets + "[1m])))",
              quantile + buckets + "))"));
    }
    String max = "max(" + name + run + ")";
    return Optional.of(new ServerMetricQuery(id, Kind.GAUGE, max, max));
  }
}
