package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.MetricDefinition;
import lab.traffic.contract.model.StrategySelection;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 여기서 확인한 식 그대로를 promtool 로 계산해 봤다(PR 본문). 식을 바꾸면 다시 계산해 본다. */
class ServerMetricQueryTest {

  private static final UUID RUN_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final String RUN = "{run_id=\"" + RUN_ID + "\"}";

  @Test
  void ticketingSeatHoldStrategyReadsOnlyItsServerMetrics() throws Exception {
    List<ServerMetricQuery> queries =
        queries(FakeScenarioServer.TICKETING_MANIFEST, "seat-hold", "pessimistic-lock");

    assertThat(queries)
        .containsExactly(
            new ServerMetricQuery(
                "expiredHolds",
                ServerMetricQuery.Kind.RATE,
                "sum(rate(ticketing_hold_expired_total" + RUN + "[1m]))",
                "sum(ticketing_hold_expired_total" + RUN + ")"),
            new ServerMetricQuery(
                "doubleSold",
                ServerMetricQuery.Kind.GAUGE,
                "max(ticketing_double_sold" + RUN + ")",
                "max(ticketing_double_sold" + RUN + ")"),
            new ServerMetricQuery(
                "lockWaitP95",
                ServerMetricQuery.Kind.PERCENTILE,
                "1000 * histogram_quantile(0.95, sum by (le) (rate(ticketing_lock_wait_seconds_bucket"
                    + RUN
                    + "[1m])))",
                "1000 * histogram_quantile(0.95, sum by (le) (ticketing_lock_wait_seconds_bucket"
                    + RUN
                    + "))"));
  }

  @Test
  void readsMetricsOfTheFixedStrategyOnTheOtherAxis() throws Exception {
    // 진입 축을 비교할 때 좌석 점유는 비관적 락으로 고정된다.
    assertThat(ids(FakeScenarioServer.TICKETING_MANIFEST, "entry", "redis-queue"))
        .containsExactly(
            "queueLength", "admittedPerSecond", "expiredHolds", "doubleSold", "lockWaitP95");
    assertThat(ids(FakeScenarioServer.TICKETING_MANIFEST, "seat-hold", "no-lock"))
        .containsExactly("expiredHolds", "doubleSold");
    assertThat(ids(FakeScenarioServer.TICKETING_MANIFEST, "seat-hold", "optimistic-lock"))
        .containsExactly("expiredHolds", "doubleSold", "retries");
  }

  @Test
  void subscriptionQueriesFollowNameAndUnit() throws Exception {
    List<ServerMetricQuery> queries =
        queries(FakeScenarioServer.SUBSCRIPTION_MANIFEST, "intake", "kafka");

    assertThat(queries)
        .extracting(ServerMetricQuery::id, ServerMetricQuery::live, ServerMetricQuery::settled)
        .containsExactly(
            org.assertj.core.api.Assertions.tuple(
                "confirmationLatencyP95",
                "1000 * histogram_quantile(0.95, sum by (le)"
                    + " (rate(subscription_confirmation_seconds_bucket"
                    + RUN
                    + "[1m])))",
                "1000 * histogram_quantile(0.95, sum by (le)"
                    + " (subscription_confirmation_seconds_bucket"
                    + RUN
                    + "))"),
            same("pendingCount", "max(subscription_pending_count" + RUN + ")"),
            same(
                "afterDeadlineRejected",
                "sum(subscription_after_deadline_rejected_total" + RUN + ")"),
            same("allocationProgress", "max(subscription_allocation_progress" + RUN + ")"),
            same("allocationDuration", "max(subscription_allocation_duration_millis" + RUN + ")"),
            org.assertj.core.api.Assertions.tuple(
                "allocationThroughput",
                "sum(rate(subscription_allocation_processed_total" + RUN + "[1m]))",
                "sum(subscription_allocation_processed_total" + RUN + ")"));
    assertThat(ids(FakeScenarioServer.SUBSCRIPTION_MANIFEST, "intake", "direct-db"))
        .doesNotContain("pendingCount");
  }

  @Test
  void skipsMetricsItCannotRead() {
    Manifest manifest =
        new Manifest()
            .scenarioId("sample")
            .metrics(
                List.of(
                    metric("noName", null, "건"),
                    // 어느 백분위인지 알 수 없다. 초 단위 값을 ms 로 보이게 하지 않는다.
                    metric("waitTime", "sample_wait_seconds", "ms"),
                    metric("waitP999", "sample_wait_seconds", "ms"),
                    metric("depth", "sample_depth", null)));

    List<ServerMetricQuery> queries =
        ServerMetricQuery.of(manifest, new StrategySelection("a", "s"), RUN_ID);

    assertThat(queries).extracting(ServerMetricQuery::id).containsExactly("waitP999", "depth");
    assertThat(queries.getFirst().live()).contains("histogram_quantile(0.999,");
  }

  private static org.assertj.core.groups.Tuple same(String id, String promql) {
    return org.assertj.core.api.Assertions.tuple(id, promql, promql);
  }

  private static MetricDefinition metric(String id, String prometheusName, String unit) {
    return new MetricDefinition()
        .id(id)
        .prometheusName(prometheusName)
        .unit(unit)
        .source(MetricDefinition.SourceEnum.SERVER);
  }

  private static List<String> ids(String manifest, String axisId, String strategyId)
      throws IOException {
    return queries(manifest, axisId, strategyId).stream().map(ServerMetricQuery::id).toList();
  }

  private static List<ServerMetricQuery> queries(String manifest, String axisId, String strategyId)
      throws IOException {
    return ServerMetricQuery.of(
        JsonMapper.shared().readValue(Files.readString(Path.of(manifest)), Manifest.class),
        new StrategySelection(axisId, strategyId),
        RUN_ID);
  }
}
