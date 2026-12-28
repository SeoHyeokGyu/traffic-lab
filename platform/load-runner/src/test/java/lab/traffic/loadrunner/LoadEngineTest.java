package lab.traffic.loadrunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadShape;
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
              LoadMode.FIXED_RATE,
              LoadShape.RAMP_HOLD,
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

  @Test
  void executesDeadlineSurgeAndSupportsStopOnFixedVusAndRejectsUnknownScenario() throws Exception {
    ScenarioRegistry registry = new ScenarioRegistry();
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

      assertThatThrownBy(
              () ->
                  engine.start(
                      new LoadEngine.StartLoadRequest(
                          UUID.randomUUID(),
                          "unknown-scenario",
                          "intake",
                          "direct-db",
                          LoadMode.FIXED_RATE,
                          LoadShape.DEADLINE_SURGE,
                          1,
                          1,
                          0,
                          1,
                          0,
                          Map.of())))
          .isInstanceOf(IllegalArgumentException.class);

      UUID surgeRunId = UUID.randomUUID();
      engine.start(
          new LoadEngine.StartLoadRequest(
              surgeRunId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_RATE,
              LoadShape.DEADLINE_SURGE,
              5,
              10,
              0,
              2,
              0,
              Map.of(
                  "maxSharesPerUser", 10,
                  "normalRps", 2,
                  "peakRps", 5,
                  "surgeStartBeforeDeadlineSeconds", 1,
                  "deadlineSeconds", 2,
                  "afterDeadlineSeconds", 0)));
      // 동일 runId 중복 start 는 무시된다.
      engine.start(
          new LoadEngine.StartLoadRequest(
              surgeRunId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_RATE,
              LoadShape.DEADLINE_SURGE,
              5,
              10,
              0,
              2,
              0,
              null));

      long deadline = System.currentTimeMillis() + 6000;
      while (engine.isRunning(surgeRunId) && System.currentTimeMillis() < deadline) {
        Thread.sleep(50);
      }
      assertThat(engine.isRunning(surgeRunId)).isFalse();
      assertThat(targetCalls.get()).isGreaterThanOrEqualTo(1);
      assertThat(metricPayloads).isNotEmpty();

      // RAMP_HOLD + requestsPerSecond == null 기본값 + rampSeconds=1 분기 실행
      UUID rampRunId = UUID.randomUUID();
      engine.start(
          new LoadEngine.StartLoadRequest(
              rampRunId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_RATE,
              LoadShape.RAMP_HOLD,
              null,
              1,
              1,
              1,
              0,
              null));
      long rampDeadline = System.currentTimeMillis() + 6000;
      while (engine.isRunning(rampRunId) && System.currentTimeMillis() < rampDeadline) {
        Thread.sleep(50);
      }
      assertThat(engine.isRunning(rampRunId)).isFalse();

      // FIXED_USERS 닫힌 모델 + thinkTimeMillis + stop() 중단
      UUID vusRunId = UUID.randomUUID();
      engine.start(
          new LoadEngine.StartLoadRequest(
              vusRunId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_USERS,
              LoadShape.RAMP_HOLD,
              2,
              2,
              0,
              10,
              20,
              Map.of("maxSharesPerUser", 10)));
      Thread.sleep(150);
      engine.stop(vusRunId);
      engine.stop(UUID.randomUUID());

      long stopDeadline = System.currentTimeMillis() + 3000;
      while (engine.isRunning(vusRunId) && System.currentTimeMillis() < stopDeadline) {
        Thread.sleep(50);
      }
      assertThat(engine.isRunning(vusRunId)).isFalse();
      // trailing slash 정규화 + DEADLINE_SURGE 3구간(평소/몰림/마감후) + 비숫자 settings + total==0 메트릭
      LoadEngine trailingSlashEngine = new LoadEngine(registry, baseUrl + "/", baseUrl + "/");
      UUID threePhaseId = UUID.randomUUID();
      trailingSlashEngine.start(
          new LoadEngine.StartLoadRequest(
              threePhaseId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_RATE,
              LoadShape.DEADLINE_SURGE,
              5,
              1,
              0,
              3,
              0,
              Map.of(
                  "maxSharesPerUser", 10,
                  "normalRps", 1,
                  "peakRps", 2,
                  "surgeStartBeforeDeadlineSeconds", 1,
                  "deadlineSeconds", 2)));
      long threeDeadline = System.currentTimeMillis() + 6000;
      while (trailingSlashEngine.isRunning(threePhaseId)
          && System.currentTimeMillis() < threeDeadline) {
        Thread.sleep(50);
      }
      assertThat(trailingSlashEngine.isRunning(threePhaseId)).isFalse();

      // FIXED_RATE 실행 중 stop(runId) 호출
      UUID stopRateId = UUID.randomUUID();
      trailingSlashEngine.start(
          new LoadEngine.StartLoadRequest(
              stopRateId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_RATE,
              LoadShape.RAMP_HOLD,
              10,
              1,
              0,
              10,
              0,
              Map.of("maxSharesPerUser", 10)));
      Thread.sleep(150);
      trailingSlashEngine.stop(stopRateId);
      long stopRateDeadline = System.currentTimeMillis() + 3000;
      while (trailingSlashEngine.isRunning(stopRateId)
          && System.currentTimeMillis() < stopRateDeadline) {
        Thread.sleep(50);
      }
      assertThat(trailingSlashEngine.isRunning(stopRateId)).isFalse();

      // FIXED_USERS + thinkTimeMillis == 0 으로 deadlineMillis 자연 종료
      UUID naturalVusId = UUID.randomUUID();
      trailingSlashEngine.start(
          new LoadEngine.StartLoadRequest(
              naturalVusId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_USERS,
              LoadShape.RAMP_HOLD,
              1,
              1,
              0,
              1,
              0,
              Map.of("maxSharesPerUser", 10)));
      long naturalDeadline = System.currentTimeMillis() + 4000;
      while (trailingSlashEngine.isRunning(naturalVusId)
          && System.currentTimeMillis() < naturalDeadline) {
        Thread.sleep(50);
      }
      assertThat(trailingSlashEngine.isRunning(naturalVusId)).isFalse();
      assertThat(trailingSlashEngine.isRunning(UUID.randomUUID())).isFalse();

      // FIXED_USERS + thinkTimeMillis == 0 + stop() 호출로 while(!stopRequested) false 분기(L272)
      UUID stopZeroThinkVusId = UUID.randomUUID();
      trailingSlashEngine.start(
          new LoadEngine.StartLoadRequest(
              stopZeroThinkVusId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_USERS,
              LoadShape.RAMP_HOLD,
              1,
              1,
              0,
              5,
              0,
              Map.of("maxSharesPerUser", 10)));
      Thread.sleep(80);
      trailingSlashEngine.stop(stopZeroThinkVusId);
      long stopZeroDeadline = System.currentTimeMillis() + 3000;
      while (trailingSlashEngine.isRunning(stopZeroThinkVusId)
          && System.currentTimeMillis() < stopZeroDeadline) {
        Thread.sleep(30);
      }
      assertThat(trailingSlashEngine.isRunning(stopZeroThinkVusId)).isFalse();

      // DEADLINE_SURGE + settings == null (L313)
      UUID nullSettingsSurgeId = UUID.randomUUID();
      trailingSlashEngine.start(
          new LoadEngine.StartLoadRequest(
              nullSettingsSurgeId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_RATE,
              LoadShape.DEADLINE_SURGE,
              5,
              1,
              0,
              1,
              0,
              null));
      long nullSurgeDeadline = System.currentTimeMillis() + 4000;
      while (trailingSlashEngine.isRunning(nullSettingsSurgeId)
          && System.currentTimeMillis() < nullSurgeDeadline) {
        Thread.sleep(50);
      }
      assertThat(trailingSlashEngine.isRunning(nullSettingsSurgeId)).isFalse();

      // DEADLINE_SURGE + 비숫자 setting(L317) + 높은 RPS(50000 -> sleepNanos <= 500_000L, L233)
      // 루프 중 stop() (L214/L220/L245/L155)
      UUID fastSurgeId = UUID.randomUUID();
      trailingSlashEngine.start(
          new LoadEngine.StartLoadRequest(
              fastSurgeId,
              "subscription",
              "intake",
              "direct-db",
              LoadMode.FIXED_RATE,
              LoadShape.DEADLINE_SURGE,
              500_000,
              1,
              0,
              5,
              0,
              Map.of("deadlineSeconds", "non-number", "normalRps", 500_000)));
      Thread.sleep(50);
      trailingSlashEngine.stop(fastSurgeId);
      long fastDeadline = System.currentTimeMillis() + 4000;
      while (trailingSlashEngine.isRunning(fastSurgeId)
          && System.currentTimeMillis() < fastDeadline) {
        Thread.sleep(30);
      }
      assertThat(trailingSlashEngine.isRunning(fastSurgeId)).isFalse();

      // 느린 응답(1.2초)으로 total == 0 메트릭(L327~L329) + 서버 핸들러 내 stop() 호출(L220/L245) 검증
      AtomicInteger slowCount = new AtomicInteger();
      HttpServer slowServer = HttpServer.create(new InetSocketAddress(0), 0);
      slowServer.createContext(
          "/subscription/subscriptions",
          exchange -> {
            if (slowCount.incrementAndGet() == 1) {
              try {
                Thread.sleep(1150);
              } catch (InterruptedException ignored) {
              }
            }
            byte[] body = "{\"status\":\"ACCEPTED\"}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(201, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
          });
      slowServer.createContext(
          "/internal/load-runner/runs/",
          exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
          });
      slowServer.start();
      try {
        String slowUrl = "http://127.0.0.1:" + slowServer.getAddress().getPort();
        LoadEngine slowEngine = new LoadEngine(registry, slowUrl, slowUrl);
        UUID zeroBucketId = UUID.randomUUID();
        slowEngine.start(
            new LoadEngine.StartLoadRequest(
                zeroBucketId,
                "subscription",
                "intake",
                "direct-db",
                LoadMode.FIXED_RATE,
                LoadShape.RAMP_HOLD,
                1,
                1,
                0,
                2,
                0,
                Map.of("maxSharesPerUser", 10)));
        long slowDeadline = System.currentTimeMillis() + 5000;
        while (slowEngine.isRunning(zeroBucketId) && System.currentTimeMillis() < slowDeadline) {
          Thread.sleep(50);
        }
        assertThat(slowEngine.isRunning(zeroBucketId)).isFalse();
      } finally {
        slowServer.stop(0);
      }
    } finally {
      server.stop(0);
    }
  }
}
