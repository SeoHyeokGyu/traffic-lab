package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lab.traffic.contract.model.LatencyPercentiles;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.OutcomeCounts;
import lab.traffic.contract.model.Phase;
import lab.traffic.contract.model.SummaryMetrics;
import lab.traffic.experiment.ServerMetrics.SettledMetrics;
import org.junit.jupiter.api.Test;

class RunSummaryCalculatorTest {

  @Test
  void skipsMissingOptionalPercentiles() {
    // 계약상 LatencyPercentiles 의 p95 · p99 는 선택 값이다.
    MetricSample onlyP50 = sample(1, 100, new LatencyPercentiles().p50(40.0), 100.0);

    SummaryMetrics summary = RunSummaryCalculator.summarize(List.of(onlyP50));

    assertThat(summary.getLatencyMillis().getP50()).isEqualTo(40.0);
    assertThat(summary.getAvgTps()).isEqualTo(100.0);
  }

  @Test
  void ignoresNullRatesAndCountsInsteadOfFailing() {
    MetricSample partial = sample(1, 10, new LatencyPercentiles().p50(5.0), null);
    partial.setOutcomes(null);
    partial.setErrorRate(null);
    MetricSample full = sample(2, 10, new LatencyPercentiles().p50(5.0).p95(6.0).p99(7.0), 20.0);

    SummaryMetrics summary = RunSummaryCalculator.summarize(List.of(partial, full));

    assertThat(summary.getAvgTps()).isEqualTo(20.0);
    assertThat(summary.getMaxTps()).isEqualTo(20.0);
    assertThat(summary.getErrorRate()).isEqualTo(0.0);
    assertThat(summary.getLatencyMillis().getP99()).isEqualTo(7.0);
  }

  @Test
  void settledValuesReplaceLastSampleAndPeaksKeepTheLargest() {
    MetricSample first = sample(1, 10, new LatencyPercentiles().p50(5.0), 10.0);
    first.setScenario(Map.of("pendingCount", 320.0, "lockWaitP95", 8.0, "holdSuccessRate", 0.5));
    MetricSample last = sample(2, 10, new LatencyPercentiles().p50(5.0), 10.0);
    last.setScenario(Map.of("pendingCount", 40.0, "lockWaitP95", 9.0, "holdSuccessRate", 1.0));
    List<MetricSample> samples = List.of(first, last);

    // LOAD 지표는 지금처럼 마지막 1초의 값이다.
    assertThat(scenario(samples, Map.of("pendingCount", 0.0, "lockWaitP95", 30.0)))
        .isEqualTo(Map.of("pendingCount", 320.0, "lockWaitP95", 30.0, "holdSuccessRate", 1.0));
    assertThat(scenario(samples, Map.of()))
        .isEqualTo(Map.of("pendingCount", 320.0, "lockWaitP95", 9.0, "holdSuccessRate", 1.0));
    assertThat(scenario(List.of(), Map.of("pendingCount", 3.0)))
        .isEqualTo(Map.of("pendingCount", 3.0));
  }

  private static Map<String, Double> scenario(
      List<MetricSample> samples, Map<String, Double> settled) {
    return RunSummaryCalculator.summarize(
            samples, new SettledMetrics(settled, Set.of("pendingCount")))
        .getScenario();
  }

  private static MetricSample sample(
      int second, int success, LatencyPercentiles latency, Double tps) {
    return new MetricSample(
        UUID.randomUUID(),
        second,
        Phase.HOLD,
        false,
        new OutcomeCounts(success, 0, 0, 0),
        tps,
        tps,
        latency,
        0.0,
        0.0,
        0.0,
        10,
        Map.of());
  }
}
