package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.LatencyPercentiles;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.MetricDefinition;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.OutcomeCounts;
import lab.traffic.contract.model.Phase;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.ScenarioDetail;
import lab.traffic.contract.model.StrategySelection;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

class PrometheusMetricsClientTest {

  @Test
  void enrichesTargetCpuDbConnectionsAndScenarioMetricsAndSummarizes() throws Exception {
    HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext(
        "/api/v1/query",
        exchange -> {
          String rawQuery = exchange.getRequestURI().getRawQuery();
          String decoded = URLDecoder.decode(rawQuery, StandardCharsets.UTF_8);
          String body;
          if (decoded.contains("process_cpu_usage")) {
            body = "{\"status\":\"success\",\"data\":{\"result\":[{\"value\":[1,\"0.64\"]}]}}";
          } else if (decoded.contains("hikaricp_connections_active")) {
            body = "{\"status\":\"success\",\"data\":{\"result\":[{\"value\":[1,\"9\"]}]}}";
          } else if (decoded.contains("subscription_pending_count")) {
            body = "{\"status\":\"success\",\"data\":{\"result\":[{\"value\":[1,\"320\"]}]}}";
          } else if (decoded.contains("subscription_confirmation_seconds_sum")) {
            body = "{\"status\":\"success\",\"data\":{\"result\":[{\"value\":[1,\"0.045\"]}]}}";
          } else {
            body = "{\"status\":\"success\",\"data\":{\"result\":[]}}";
          }
          byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, bytes.length);
          exchange.getResponseBody().write(bytes);
          exchange.close();
        });
    server.start();

    try {
      String baseUrl = "http://localhost:" + server.getAddress().getPort();
      PrometheusMetricsClient client = new PrometheusMetricsClient(RestClient.create(), baseUrl);

      UUID runId = UUID.randomUUID();
      Manifest manifest =
          new Manifest()
              .scenarioId("subscription")
              .metrics(
                  List.of(
                      new MetricDefinition().id("subscription_pending_count"),
                      new MetricDefinition().id("subscription_confirmation_seconds")));
      ScenarioDetail scenarioDetail = new ScenarioDetail().manifest(manifest);
      RunDetail detail =
          new RunDetail(
              runId,
              UUID.randomUUID(),
              "subscription",
              new StrategySelection("intake", "redis-stream"),
              RunState.RUNNING,
              "operator",
              OffsetDateTime.now(),
              new RunSettings(
                  "2026-12-13.1",
                  new StrategySelection("intake", "redis-stream"),
                  Map.of(),
                  new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10)),
              "2026-12-13.1");
      StoredRun stored = new StoredRun(detail, scenarioDetail);

      MetricSample sample =
          new MetricSample(
              runId,
              10,
              Phase.SURGE,
              false,
              new OutcomeCounts(100, 0, 0, 0),
              100.0,
              100.0,
              new LatencyPercentiles(),
              0.0,
              0.0,
              0.0,
              50,
              Map.of());

      client.enrich(stored, sample);

      assertThat(sample.getTargetCpu()).isEqualTo(0.64);
      assertThat(sample.getDbActiveConnections()).isEqualTo(9);
      assertThat(sample.getScenario())
          .containsEntry("subscription_pending_count", 320.0)
          .containsEntry("subscription_confirmation_seconds", 0.045);

      var summary = RunSummaryCalculator.summarize(List.of(sample));
      assertThat(summary.getScenario())
          .containsEntry("subscription_pending_count", 320.0)
          .containsEntry("subscription_confirmation_seconds", 0.045);
    } finally {
      server.stop(0);
    }
  }

  @Test
  void ignoresEmptyUrlAndPrometheusErrorsGracefully() {
    PrometheusMetricsClient disabled = new PrometheusMetricsClient(RestClient.create(), "");
    PrometheusMetricsClient unreachable =
        new PrometheusMetricsClient(RestClient.create(), "http://127.0.0.1:1");

    UUID runId = UUID.randomUUID();
    RunDetail detail =
        new RunDetail(
            runId,
            UUID.randomUUID(),
            "subscription",
            new StrategySelection("intake", "redis-stream"),
            RunState.RUNNING,
            "operator",
            OffsetDateTime.now(),
            new RunSettings(
                "2026-12-13.1",
                new StrategySelection("intake", "redis-stream"),
                Map.of(),
                new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10)),
            "2026-12-13.1");
    StoredRun stored =
        new StoredRun(
            detail,
            new ScenarioDetail()
                .manifest(
                    new Manifest()
                        .scenarioId("subscription")
                        .metrics(
                            List.of(new MetricDefinition().id("subscription_pending_count")))));
    MetricSample sample =
        new MetricSample(
            runId,
            1,
            Phase.HOLD,
            false,
            new OutcomeCounts(10, 0, 0, 0),
            10.0,
            10.0,
            new LatencyPercentiles(),
            0.0,
            0.0,
            0.0,
            10,
            Map.of());

    disabled.enrich(stored, sample);
    unreachable.enrich(stored, sample);

    assertThat(sample.getTargetCpu()).isNull();
    assertThat(sample.getDbActiveConnections()).isNull();
  }
}
