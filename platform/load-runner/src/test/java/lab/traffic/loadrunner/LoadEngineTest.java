package lab.traffic.loadrunner;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class LoadEngineTest {

  @Test
  void discoversSampleAndSubscriptionScenariosAndSendsMetrics() throws Exception {
    ScenarioRegistry registry = new ScenarioRegistry();
    assertThat(registry.find("sample")).isPresent();
    assertThat(registry.find("subscription")).isPresent();

    AtomicInteger targetCalls = new AtomicInteger();
    List<String> metricPayloads = new CopyOnWriteArrayList<>();

    HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext(
        "/subscription/subscriptions",
        exchange -> {
          targetCalls.incrementAndGet();
          byte[] body = "{\"status\":\"ACCEPTED\"}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(201, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.createContext(
        "/internal/load-runner/runs/",
        exchange -> {
          byte[] body = exchange.getRequestBody().readAllBytes();
          if (exchange.getRequestURI().getPath().endsWith("/metrics")) {
            metricPayloads.add(new String(body, StandardCharsets.UTF_8));
          }
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.start();

    try {
      String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
      LoadEngine engine = new LoadEngine(registry, baseUrl, baseUrl);
      UUID runId = UUID.randomUUID();

      engine.start(
          new LoadEngine.StartLoadRequest(
              runId,
              "subscription",
              "intake",
              "direct-db",
              "FIXED_RATE",
              "RAMP_HOLD",
              5,
              5,
              0,
              1,
              0,
              Map.of("maxSharesPerUser", 10)));

      long deadline = System.currentTimeMillis() + 5000;
      while (engine.isRunning(runId) && System.currentTimeMillis() < deadline) {
        Thread.sleep(50);
      }

      assertThat(engine.isRunning(runId)).isFalse();
      assertThat(targetCalls.get()).isGreaterThanOrEqualTo(1);
      assertThat(metricPayloads).isNotEmpty();
    } finally {
      server.stop(0);
    }
  }
}
