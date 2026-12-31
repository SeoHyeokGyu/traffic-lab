package lab.traffic.loadrunner;

import static org.assertj.core.api.Assertions.assertThat;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.loadrunner.api.HttpMethod;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.RequestKind;
import org.junit.jupiter.api.Test;

class LoadGeneratorAccuracyTest {

  @Test
  void fixedRateArrivalIntervalMatchesTargetRateAndPreventsCoordinatedOmission() throws Exception {
    List<Long> arrivalNanos = Collections.synchronizedList(new ArrayList<>());

    HttpServer server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext(
        "/subscription/subscriptions",
        exchange -> {
          arrivalNanos.add(System.nanoTime());
          byte[] body = "{\"status\":\"ACCEPTED\"}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(201, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.createContext(
        "/slow",
        exchange -> {
          try {
            Thread.sleep(30);
          } catch (InterruptedException ignored) {
          }
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.createContext(
        "/internal/load-runner/runs/",
        exchange -> {
          exchange.sendResponseHeaders(200, -1);
          exchange.close();
        });
    server.start();

    try {
      String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
      LoadEngine engine = new LoadEngine(new ScenarioRegistry(), baseUrl, baseUrl);
      UUID runId = UUID.randomUUID();
      // 20 req/s -> 기대 도착 간격 50ms
      engine.start(
          new LoadEngine.StartLoadRequest(
              runId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_RATE,
              LoadShape.RAMP_HOLD,
              20,
              1,
              0,
              2,
              0,
              Map.of("maxSharesPerUser", 10)));

      long deadline = System.currentTimeMillis() + 5000;
      while (engine.isRunning(runId) && System.currentTimeMillis() < deadline) {
        Thread.sleep(30);
      }
      assertThat(arrivalNanos).hasSizeGreaterThanOrEqualTo(30);

      List<Long> sorted = arrivalNanos.stream().sorted().toList();
      double totalGapMillis = (sorted.getLast() - sorted.getFirst()) / 1_000_000.0;
      double avgIntervalMillis = totalGapMillis / (sorted.size() - 1);
      assertThat(avgIntervalMillis).isBetween(25.0, 75.0);

      // Coordinated omission 방지: 예정 시각(120ms 전)부터 지연을 측정해 30ms 처리 포함 >= 140ms 기록
      SecondBucket bucket = new SecondBucket();
      HttpMeasuredClient client =
          new HttpMeasuredClient(HttpClient.newHttpClient(), baseUrl, bucket);
      long scheduledNanos = System.nanoTime() - 120_000_000L;
      ScopedValue.where(
              HttpMeasuredClient.SCHEDULED_START_NANOS,
              new HttpMeasuredClient.ScheduledStart(scheduledNanos))
          .run(() ->
              client.execute(
                  new LoadRequest(
                      HttpMethod.GET, "/slow", Map.of(), null, RequestKind.PRIMARY, null),
                  r -> Outcome.SUCCESS));
      assertThat(bucket.snapshotAndReset().p99()).isGreaterThanOrEqualTo(140.0);
    } finally {
      server.stop(0);
    }
  }
}
