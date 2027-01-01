package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import lab.traffic.contract.model.LatencyPercentiles;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.OutcomeCounts;
import lab.traffic.contract.model.Phase;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.ScenarioDetail;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.experiment.ServerMetrics.SettledMetrics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class ServerMetricsTest {

  private static final int REPEATS = 20;

  private final AtomicLong clock = new AtomicLong();
  private FakePrometheus prometheus;
  private ServerMetrics metrics;

  @BeforeEach
  void setUp() throws Exception {
    prometheus = new FakePrometheus();
  }

  @AfterEach
  void tearDown() {
    if (metrics != null) {
      metrics.stop();
    }
    prometheus.close();
  }

  @Test
  void attachesLatestReadingsWithoutOverwritingLoadValues() throws Exception {
    prometheus.answer(
        answers(
            Map.of(
                "process_cpu_usage", "0.64",
                "hikaricp_connections_active", "9",
                "rate(ticketing_hold_expired_total", "2.5",
                "ticketing_double_sold", "7")));
    metrics = started("no-lock");
    awaitRounds(1);

    MetricSample sample = sample(Map.of("holdSuccessRate", 0.9, "doubleSold", 1.0));
    metrics.attachTo(sample);

    assertThat(sample.getTargetCpu()).isEqualTo(0.64);
    assertThat(sample.getDbActiveConnections()).isEqualTo(9);
    assertThat(sample.getScenario())
        .containsOnly(
            Map.entry("holdSuccessRate", 0.9),
            Map.entry("doubleSold", 1.0),
            Map.entry("expiredHolds", 2.5));
  }

  @Test
  void readsTheConnectionPoolUnderTest() throws Exception {
    metrics = started("no-lock");
    awaitRounds(1);

    assertThat(prometheus.queries())
        .contains(
            "process_cpu_usage{eureka_app=\"TICKETING-SERVICE\"}",
            "hikaricp_connections_active{eureka_app=\"TICKETING-SERVICE\",pool!=\"control\"}")
        .noneMatch(query -> query.contains("lock_wait") || query.contains("holdSuccessRate"));
  }

  @Test
  void keepsLastValueForThirtySecondsWhileQueriesFail() throws Exception {
    prometheus.answer(answers(Map.of("ticketing_double_sold", "7")));
    metrics = started("no-lock");
    awaitRounds(1);
    prometheus.answer(query -> FakePrometheus.ERROR);
    awaitRounds(2);

    clock.set(Duration.ofSeconds(30).toNanos());
    assertThat(attached()).containsEntry("doubleSold", 7.0);
    clock.set(Duration.ofSeconds(31).toNanos());
    assertThat(attached()).isEmpty();
  }

  @Test
  void dropsValueWhenTheSeriesDisappears() throws Exception {
    prometheus.answer(answers(Map.of("ticketing_double_sold", "7")));
    metrics = started("no-lock");
    awaitRounds(1);
    assertThat(attached()).containsKey("doubleSold");

    prometheus.answer(query -> FakePrometheus.EMPTY);
    awaitRounds(2);

    assertThat(attached()).isEmpty();
  }

  @RepeatedTest(REPEATS)
  void lateAnswerAfterStopIsDiscarded() throws Exception {
    CountDownLatch asked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    prometheus.answer(query -> {
      asked.countDown();
      await(release);
      return "1";
    });
    metrics = started("no-lock");
    await(asked);

    metrics.stop();
    release.countDown();
    Thread.sleep(20);

    MetricSample sample = sample(Map.of());
    metrics.attachTo(sample);
    assertThat(sample.getTargetCpu()).isNull();
    assertThat(prometheus.queries()).hasSize(1);
  }

  @Test
  void answerReadJustAsItStopsIsDiscarded() throws Exception {
    // 응답을 다 받은 뒤 멈추면 인터럽트로는 막히지 않는다.
    CountDownLatch answered = new CountDownLatch(1);
    RestClient stopping =
        RestClient.builder()
            .requestInterceptor((request, body, execution) -> {
              metrics.stop();
              answered.countDown();
              var response =
                  new MockClientHttpResponse(
                      "{\"status\":\"success\",\"data\":{\"result\":[{\"value\":[1,\"1\"]}]}}"
                          .getBytes(StandardCharsets.UTF_8),
                      200);
              response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
              return response;
            })
            .build();
    metrics = metrics("no-lock", new PrometheusMetricsClient(stopping, prometheus.baseUrl()));
    metrics.start();
    await(answered);
    Thread.sleep(50);

    MetricSample sample = sample(Map.of());
    metrics.attachTo(sample);
    assertThat(sample.getTargetCpu()).isNull();
  }

  @RepeatedTest(REPEATS)
  void attachingDoesNotWaitForASlowPrometheus() throws Exception {
    CountDownLatch asked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    prometheus.answer(query -> {
      asked.countDown();
      await(release);
      return "1";
    });
    metrics = started("no-lock");
    await(asked);

    // 조회가 끝나지 않은 채로 돌아온다. 기다린다면 여기서 멈춰 테스트가 실패한다.
    Thread attaching = Thread.ofVirtual().start(() -> metrics.attachTo(sample(Map.of())));
    assertThat(attaching.join(Duration.ofSeconds(2))).isTrue();
    release.countDown();
  }

  @Test
  void settledRateDividesTheTotalByActualLoadTime() throws Exception {
    prometheus.answer(answers(Map.of("sum(ticketing_hold_exp", "90")));
    metrics = started("no-lock");
    awaitRounds(1);
    metrics.stop();

    assertThat(metrics.settle(45).values()).containsEntry("expiredHolds", 2.0);
    assertThat(metrics.settle(0).values()).doesNotContainKey("expiredHolds");
  }

  @Test
  void counterSeenOnlyOnceStillHasASettledRate() throws Exception {
    // rate 는 표본이 둘 있어야 나온다. 15초마다 수집하므로 짧은 실험에서는 끝까지 비어 있을 수 있다.
    prometheus.answer(answers(Map.of("sum(ticketing_hold_exp", "90")));
    metrics = started("no-lock");
    awaitRounds(1);
    metrics.stop();

    assertThat(attached()).isEmpty();
    assertThat(metrics.settle(45).values()).containsEntry("expiredHolds", 2.0);
  }

  @Test
  void counterNotSeenDuringLoadHasNoRate() throws Exception {
    // 5.2 의 배정 처리 건수는 후처리에서만 늘어난다.
    metrics = started("no-lock");
    awaitRounds(1);
    metrics.stop();
    prometheus.answer(
        answers(Map.of("sum(ticketing_hold_exp", "90", "ticketing_double_sold", "4")));

    SettledMetrics settled = metrics.settle(45);

    assertThat(settled.values()).containsOnly(Map.entry("doubleSold", 4.0));
    assertThat(settled.peakIds()).containsExactly("doubleSold");
  }

  @RepeatedTest(REPEATS)
  void settleGivesUpAtTheTimeoutAndKeepsWhatItRead() throws Exception {
    CountDownLatch release = new CountDownLatch(1);
    prometheus.answer(query -> {
      if (query.contains("lock_wait")) {
        await(release);
      }
      return "4";
    });
    metrics = metrics("pessimistic-lock", client(prometheus.baseUrl()), Duration.ofMillis(500));

    long startedAt = System.nanoTime();
    SettledMetrics settled = metrics.settle(45);

    assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofSeconds(2));
    assertThat(settled.values()).containsOnly(Map.entry("doubleSold", 4.0));
    release.countDown();
  }

  @RepeatedTest(REPEATS)
  void settleReturnsAtOnceWhenInterrupted() throws Exception {
    Thread.currentThread().interrupt();

    SettledMetrics settled = metrics("no-lock", prometheus.baseUrl()).settle(45);

    assertThat(Thread.interrupted()).isTrue();
    assertThat(settled.peakIds()).containsExactly("doubleSold");
  }

  @Test
  void failedOrMissingPrometheusLeavesEverythingEmpty() throws Exception {
    for (String url : List.of("", "http://127.0.0.1:1")) {
      metrics = metrics("no-lock", url);
      metrics.start();
      MetricSample sample = sample(Map.of("holdSuccessRate", 0.9));
      metrics.attachTo(sample);
      metrics.stop();

      assertThat(sample.getTargetCpu()).isNull();
      assertThat(sample.getDbActiveConnections()).isNull();
      assertThat(sample.getScenario()).containsOnly(Map.entry("holdSuccessRate", 0.9));
      assertThat(metrics.settle(45).values()).isEmpty();
    }
  }

  private ServerMetrics started(String strategyId) throws Exception {
    ServerMetrics started = metrics(strategyId, prometheus.baseUrl());
    started.start();
    return started;
  }

  private ServerMetrics metrics(String strategyId, String prometheusUrl) throws Exception {
    return metrics(strategyId, client(prometheusUrl));
  }

  private ServerMetrics metrics(String strategyId, PrometheusMetricsClient client)
      throws Exception {
    return metrics(strategyId, client, Duration.ofSeconds(2));
  }

  private static PrometheusMetricsClient client(String url) {
    return new PrometheusMetricsClient(
        ExperimentHttpConfig.restClient(
            new ExperimentOrchestratorTest.TestProperties().build("http://127.0.0.1:1")),
        url);
  }

  private ServerMetrics metrics(
      String strategyId, PrometheusMetricsClient client, Duration settledTimeout) throws Exception {
    Manifest manifest =
        JsonMapper.shared()
            .readValue(
                Files.readString(Path.of(FakeScenarioServer.TICKETING_MANIFEST)), Manifest.class);
    StrategySelection strategy = new StrategySelection("seat-hold", strategyId);
    LoadSettings load = new LoadSettings(LoadMode.FIXED_RATE, LoadShape.RAMP_HOLD, 10, 0, 10);
    RunDetail detail =
        new RunDetail(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "ticketing",
            strategy,
            RunState.RUNNING,
            "operator",
            OffsetDateTime.now(),
            new RunSettings("v", strategy, Map.of(), load),
            "v");
    ExperimentProperties properties =
        new ExperimentOrchestratorTest.TestProperties()
            .withSettledTimeout(settledTimeout)
            .build("http://127.0.0.1:1");
    return new ServerMetrics(
        client, detail, new ScenarioDetail().manifest(manifest), properties, clock::get);
  }

  private Map<String, Double> attached() {
    MetricSample sample = sample(Map.of());
    metrics.attachTo(sample);
    return sample.getScenario();
  }

  /** 지금부터 n 번의 읽기가 처음부터 끝까지 끝나기를 기다린다. 다음 읽기의 첫 조회가 왔으면 앞 읽기는 반영됐다. */
  private void awaitRounds(int n) throws InterruptedException {
    long before = rounds();
    await(() -> rounds() > before + n);
  }

  private long rounds() {
    return prometheus.queries().stream().filter(q -> q.startsWith("process_cpu_usage")).count();
  }

  private static void await(BooleanSupplier condition) throws InterruptedException {
    long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
    while (!condition.getAsBoolean()) {
      assertThat(System.nanoTime()).as("timed out").isLessThan(deadline);
      Thread.sleep(2);
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** 식에 들어 있는 글자로 답을 고른다. 없으면 시계열이 없는 것이다. */
  private static Function<String, String> answers(Map<String, String> byFragment) {
    return query ->
        byFragment.entrySet().stream()
            .filter(entry -> query.contains(entry.getKey()))
            .map(Map.Entry::getValue)
            .findFirst()
            .orElse(FakePrometheus.EMPTY);
  }

  private static MetricSample sample(Map<String, Double> scenario) {
    return new MetricSample(
        UUID.randomUUID(),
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
        new HashMap<>(scenario));
  }
}
