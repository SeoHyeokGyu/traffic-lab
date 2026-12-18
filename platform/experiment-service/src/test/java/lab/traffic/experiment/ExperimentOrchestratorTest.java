package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import lab.traffic.contract.model.CreateRunsRequest;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.StrategySelection;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.discovery.DiscoveryClient;

class ExperimentOrchestratorTest {

  @Test
  void executesFullScenarioLifecycleAgainstTargetAndLoadRunner() throws Exception {
    String manifestJson =
        Files.readString(
            Path.of("../scenario-contract/src/main/openapi/examples/subscription-manifest.json"));
    AtomicBoolean resetCalled = new AtomicBoolean(false);

    HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext(
        "/internal/scenario/manifest", exchange -> respondJson(exchange, 200, manifestJson));
    server.createContext(
        "/internal/scenario/runs/",
        exchange -> {
          String path = exchange.getRequestURI().getPath();
          if (path.endsWith("/prepare")
              || path.endsWith("/postprocess")
              || path.endsWith("/verify")) {
            if ("POST".equals(exchange.getRequestMethod())) {
              respondJson(
                  exchange,
                  202,
                  "{\"runId\":\""
                      + UUID.randomUUID()
                      + "\",\"state\":\"SUCCEEDED\",\"progress\":1.0}");
            } else if (path.endsWith("/verify")) {
              respondJson(
                  exchange,
                  200,
                  "{\"runId\":\""
                      + UUID.randomUUID()
                      + "\",\"state\":\"SUCCEEDED\",\"result\":{\"passed\":true,\"checks\":[],\"mismatches\":[],\"mismatchesTruncated\":false}}");
            } else {
              respondJson(
                  exchange,
                  200,
                  "{\"runId\":\""
                      + UUID.randomUUID()
                      + "\",\"state\":\"SUCCEEDED\",\"progress\":1.0}");
            }
            return;
          }
          if (path.endsWith("/status")) {
            respondJson(
                exchange,
                200,
                "{\"runId\":\"" + UUID.randomUUID() + "\",\"endConditionMet\":true}");
            return;
          }
          if (path.endsWith("/reset")) {
            resetCalled.set(true);
            respondJson(
                exchange,
                200,
                "{\"runId\":\""
                    + UUID.randomUUID()
                    + "\",\"state\":\"SUCCEEDED\",\"progress\":1.0}");
            return;
          }
          respondJson(exchange, 404, "{}");
        });
    server.createContext(
        "/control/runs/", exchange -> respondJson(exchange, 202, "{\"running\":true}"));
    server.start();

    try {
      String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
      @SuppressWarnings("unchecked")
      ObjectProvider<DiscoveryClient> provider = mock(ObjectProvider.class);
      ScenarioRegistryService registry = new ScenarioRegistryService(provider, baseUrl, "", "");
      RunSseHub sseHub = new RunSseHub();
      ExperimentOrchestrator orchestrator = new ExperimentOrchestrator(registry, sseHub, baseUrl);

      CreateRunsRequest request =
          new CreateRunsRequest(
              "subscription",
              new RunSettings(
                  "2026-12-13.1",
                  new StrategySelection("intake", "direct-db"),
                  Map.of(),
                  new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10)),
              1);

      var batch = orchestrator.createRuns(request);
      UUID runId = batch.getRuns().getFirst().getRunId();

      long deadline = System.currentTimeMillis() + 8000;
      while (!orchestrator.isTerminal(runId) && System.currentTimeMillis() < deadline) {
        Thread.sleep(50);
      }

      var detail = orchestrator.getRun(runId).orElseThrow();
      assertThat(detail.getState()).isEqualTo(RunState.COMPLETED);
      assertThat(detail.getVerification()).isNotNull();
      assertThat(detail.getVerification().getPassed()).isTrue();
      assertThat(resetCalled.get()).isTrue();
    } finally {
      server.stop(0);
    }
  }

  private static void respondJson(
      com.sun.net.httpserver.HttpExchange exchange, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }
}
