package lab.traffic.loadrunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.loadrunner.api.HttpMethod;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadScenario;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.RequestKind;
import lab.traffic.loadrunner.api.ScenarioRunContext;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** LoadEngine 을 거친 지연 측정의 기준 시각을 검증한다. */
class LoadEngineLatencyTest {

  private static final long SLOW_MILLIS = 1_000;
  private static final long LATE_MILLIS = 800;
  private static final double BOUND_MILLIS = 600;

  @Test
  void fixedRateDoesNotAddEarlierAttemptToLaterRequestLatency() throws Exception {
    Run run =
        run(
            LoadMode.FIXED_RATE,
            2,
            context -> {
              send(context, "/slow", Outcome.CONTENTION);
              send(context, "/fast", Outcome.SUCCESS);
            });

    assertThat(run.total("contention")).isEqualTo(2);
    assertThat(run.total("success")).isEqualTo(2);
    assertThat(run.successLatencies("p99"))
        .allSatisfy(p99 -> assertThat(p99).isLessThan(BOUND_MILLIS));
  }

  @Test
  void fixedRateMeasuresEveryUsersFirstRequestFromItsOwnSchedule() throws Exception {
    Run run =
        run(
            LoadMode.FIXED_RATE,
            2,
            context -> {
              Thread.sleep(LATE_MILLIS);
              send(context, "/fast", Outcome.SUCCESS);
            });

    assertThat(run.total("success")).isEqualTo(2);
    // 한 구간의 표본이 둘 이하라 p50 은 가장 작은 값이다.
    assertThat(run.successLatencies("p50"))
        .allSatisfy(p50 -> assertThat(p50).isGreaterThanOrEqualTo(LATE_MILLIS));
  }

  @Test
  void fixedUsersMeasuresFromSendTime() throws Exception {
    Run run =
        run(
            LoadMode.FIXED_USERS,
            1,
            context -> {
              Thread.sleep(LATE_MILLIS);
              send(context, "/fast", Outcome.SUCCESS);
            });

    assertThat(run.total("success")).isPositive();
    assertThat(run.successLatencies("p99"))
        .allSatisfy(p99 -> assertThat(p99).isLessThan(BOUND_MILLIS));
  }

  private interface VirtualUser {
    void execute(ScenarioRunContext context) throws InterruptedException;
  }

  private record Run(List<JsonNode> samples) {

    long total(String outcome) {
      return samples.stream().mapToLong(s -> s.path("outcomes").path(outcome).asLong()).sum();
    }

    List<Double> successLatencies(String percentile) {
      return samples.stream()
          .filter(s -> s.path("outcomes").path("success").asLong() > 0)
          .map(s -> s.path("latencyMillis").path(percentile).asDouble())
          .toList();
    }
  }

  private static void send(ScenarioRunContext context, String path, Outcome outcome) {
    context
        .http()
        .execute(
            new LoadRequest(HttpMethod.GET, path, Map.of(), null, RequestKind.PRIMARY, null),
            response -> response.statusCode() == 200 ? outcome : Outcome.FAILURE);
  }

  /** 1초짜리 부하를 끝까지 돌리고 experiment-service 가 받은 1초 지표를 돌려준다. */
  private static Run run(LoadMode mode, int load, VirtualUser user) throws Exception {
    List<JsonNode> samples = new CopyOnWriteArrayList<>();
    JsonMapper mapper = JsonMapper.builder().build();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    ExecutorService serverExecutor = Executors.newVirtualThreadPerTaskExecutor();
    server.setExecutor(serverExecutor);
    server.createContext(
        "/",
        exchange -> {
          byte[] body = exchange.getRequestBody().readAllBytes();
          String path = exchange.getRequestURI().getPath();
          if (path.endsWith("/metrics")) {
            samples.add(mapper.readTree(body));
          } else if (path.equals("/slow")) {
            try {
              Thread.sleep(SLOW_MILLIS);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.start();

    try {
      LoadScenario scenario =
          new LoadScenario() {
            @Override
            public String scenarioId() {
              return "latency";
            }

            @Override
            public void executeVirtualUser(ScenarioRunContext context, long userSequence)
                throws InterruptedException {
              user.execute(context);
            }
          };
      ScenarioRegistry registry = mock(ScenarioRegistry.class);
      when(registry.find("latency")).thenReturn(Optional.of(scenario));

      String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
      LoadEngine engine = new LoadEngine(registry, baseUrl, baseUrl);
      UUID runId = UUID.randomUUID();
      engine.start(
          new LoadEngine.StartLoadRequest(
              runId,
              "latency",
              "axis",
              "strategy",
              mode,
              LoadShape.RAMP_HOLD,
              load,
              load,
              0,
              1,
              0,
              Map.of()));

      long deadline = System.currentTimeMillis() + 15_000;
      while (engine.isRunning(runId) && System.currentTimeMillis() < deadline) {
        Thread.sleep(50);
      }
      assertThat(engine.isRunning(runId)).isFalse();
      return new Run(samples);
    } finally {
      server.stop(0);
      serverExecutor.shutdownNow();
    }
  }
}
