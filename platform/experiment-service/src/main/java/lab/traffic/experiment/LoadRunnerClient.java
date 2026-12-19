package lab.traffic.experiment;

import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.RunDetail;
import org.springframework.web.client.RestClient;

/** load-runner 제어 API(control 네트워크, 결정 018). */
final class LoadRunnerClient {

  private static final int DEFAULT_REQUESTS_PER_SECOND = 50;

  private final RestClient http;
  private final String baseUrl;

  LoadRunnerClient(RestClient http, String baseUrl) {
    this.http = http;
    this.baseUrl = baseUrl;
  }

  void start(RunDetail detail) {
    var load = detail.getSettings().getLoad();
    Map<String, Object> body =
        Map.ofEntries(
            Map.entry("runId", detail.getRunId()),
            Map.entry("scenarioId", detail.getScenarioId()),
            Map.entry("axisId", detail.getStrategy().getAxisId()),
            Map.entry("strategyId", detail.getStrategy().getStrategyId()),
            Map.entry("mode", load.getMode().getValue()),
            Map.entry("shape", load.getShape().getValue()),
            Map.entry(
                "requestsPerSecond",
                load.getRequestsPerSecond() == null
                    ? DEFAULT_REQUESTS_PER_SECOND
                    : load.getRequestsPerSecond()),
            Map.entry("virtualUsers", load.getVirtualUsers()),
            Map.entry("rampSeconds", load.getRampSeconds()),
            Map.entry("holdSeconds", load.getHoldSeconds()),
            Map.entry(
                "thinkTimeMillis",
                load.getThinkTimeMillis() == null ? 0L : load.getThinkTimeMillis()),
            Map.entry("settings", detail.getSettings().getSettings()));
    http.post()
        .uri(baseUrl + "/control/runs/" + detail.getRunId() + "/start")
        .body(body)
        .retrieve()
        .toBodilessEntity();
  }

  void stop(UUID runId) {
    http.post().uri(baseUrl + "/control/runs/" + runId + "/stop").retrieve().toBodilessEntity();
  }
}
