package lab.traffic.experiment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.DoubleStream;
import lab.traffic.contract.model.LatencyPercentiles;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.OutcomeCounts;
import lab.traffic.contract.model.Phase;
import lab.traffic.contract.model.SummaryMetrics;
import lab.traffic.experiment.ServerMetrics.SettledMetrics;

/**
 * 1초 지표로 결과 요약(§4.4)을 만든다. WARMUP 구간은 뺀다.
 *
 * <p>전체 구간 지연 백분위는 원본 응답 시간 분포를 합쳐 계산해야 한다(기능 명세 §4.3). load-runner 는 1초마다 p50 · p95 · p99 만 보내므로
 * 정확히 합칠 수 없다. 그래서 1초 구간마다 성공 건수를 무게로 백분위 지점에 나눠 싣고(50% 는 p50, 45% 는 p95, 5% 는 p99 값으로) 그 분포에서 백분위를
 * 구한다. 구간마다 평균하던 방식과 달리 요청이 많은 구간이 결과를 정한다. 그래도 근사다.
 */
final class RunSummaryCalculator {

  // TODO: load-runner 가 1초 집계에 지연 히스토그램(예: HdrHistogram 직렬화 또는 고정 버킷 경계 + 건수,
  //  성공 요청만)을 실어 보내면 그 히스토그램을 합쳐 정확한 백분위를 낸다. MetricSample 에 선택 필드로 더하는 계약 변경이며 B 담당이다.
  private static final double P50_SHARE = 0.50;
  private static final double P95_SHARE = 0.45;
  private static final double P99_SHARE = 0.05;

  private RunSummaryCalculator() {}

  static SummaryMetrics summarize(List<MetricSample> samples) {
    return summarize(samples, SettledMetrics.NONE);
  }

  static SummaryMetrics summarize(List<MetricSample> samples, SettledMetrics settled) {
    List<MetricSample> effective =
        samples.stream().filter(s -> s.getPhase() != Phase.WARMUP).toList();
    if (effective.isEmpty()) {
      return new SummaryMetrics()
          .avgTps(0.0)
          .maxTps(0.0)
          .avgSuccessTps(0.0)
          .latencyMillis(new LatencyPercentiles())
          .errorRate(0.0)
          .rejectionRate(0.0)
          .contentionRate(0.0)
          .scenario(summarizeScenario(effective, settled));
    }
    return new SummaryMetrics()
        .avgTps(average(effective, MetricSample::getTps))
        .maxTps(values(effective, MetricSample::getTps).max().orElse(0.0))
        .avgSuccessTps(average(effective, MetricSample::getSuccessTps))
        .latencyMillis(latency(effective))
        .errorRate(average(effective, MetricSample::getErrorRate))
        .rejectionRate(average(effective, MetricSample::getRejectionRate))
        .contentionRate(average(effective, MetricSample::getContentionRate))
        .scenario(summarizeScenario(effective, settled));
  }

  /** 1초 지표의 마지막 값(peakIds 는 최댓값)을 쓰고, 끝난 뒤에 읽은 값이 있으면 그것으로 바꾼다(peakIds 는 큰 쪽). */
  private static Map<String, Double> summarizeScenario(
      List<MetricSample> samples, SettledMetrics settled) {
    Map<String, Double> summary = new LinkedHashMap<>();
    for (MetricSample sample : samples) {
      if (sample.getScenario() == null) {
        continue;
      }
      for (Map.Entry<String, Double> entry : sample.getScenario().entrySet()) {
        if (entry.getValue() != null) {
          put(summary, settled, entry.getKey(), entry.getValue());
        }
      }
    }
    settled.values().forEach((id, value) -> put(summary, settled, id, value));
    return summary;
  }

  private static void put(
      Map<String, Double> summary, SettledMetrics settled, String id, double value) {
    if (settled.peakIds().contains(id)) {
      summary.merge(id, value, Math::max);
    } else {
      summary.put(id, value);
    }
  }

  /** 값이 없는(null) 초는 빼고 평균한다. */
  private static double average(List<MetricSample> samples, Function<MetricSample, Double> f) {
    return values(samples, f).average().orElse(0.0);
  }

  private static DoubleStream values(List<MetricSample> samples, Function<MetricSample, Double> f) {
    return samples.stream().map(f).filter(Objects::nonNull).mapToDouble(Double::doubleValue);
  }

  /** 성공이 없으면 비운다(LatencyPercentiles 설명). */
  private static LatencyPercentiles latency(List<MetricSample> samples) {
    List<WeightedValue> points = new ArrayList<>();
    for (MetricSample sample : samples) {
      OutcomeCounts outcomes = sample.getOutcomes();
      int success = outcomes == null || outcomes.getSuccess() == null ? 0 : outcomes.getSuccess();
      LatencyPercentiles p = sample.getLatencyMillis();
      if (success <= 0 || p == null) {
        continue;
      }
      // p95 · p99 는 계약상 선택 값이다. 없는 지점은 싣지 않는다.
      addPoint(points, p.getP50(), success * P50_SHARE);
      addPoint(points, p.getP95(), success * P95_SHARE);
      addPoint(points, p.getP99(), success * P99_SHARE);
    }
    if (points.isEmpty()) {
      return new LatencyPercentiles();
    }
    points.sort(Comparator.comparingDouble(WeightedValue::value));
    double total = points.stream().mapToDouble(WeightedValue::weight).sum();
    return new LatencyPercentiles()
        .p50(quantile(points, total, 0.50))
        .p95(quantile(points, total, 0.95))
        .p99(quantile(points, total, 0.99));
  }

  private static void addPoint(List<WeightedValue> points, Double value, double weight) {
    if (value != null) {
      points.add(new WeightedValue(value, weight));
    }
  }

  private static double quantile(List<WeightedValue> sorted, double total, double q) {
    double target = q * total;
    double cumulative = 0.0;
    for (WeightedValue point : sorted) {
      cumulative += point.weight();
      if (cumulative >= target - 1e-9) {
        return point.value();
      }
    }
    return sorted.getLast().value();
  }

  private record WeightedValue(double value, double weight) {}
}
