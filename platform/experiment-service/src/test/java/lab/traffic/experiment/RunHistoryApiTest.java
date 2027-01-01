package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.StrategySelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.convention.TestBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 끝난 실험을 미리 넣고 띄운 서버에서 이력 목록을 HTTP 로 조회한다. 실험을 새로 등록하지 않아 목록이 바뀌지 않는다. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "CONFIG_SERVER_IMPORT=optional:configserver:",
      "spring.cloud.config.enabled=false",
      "eureka.client.enabled=false",
      "management.server.port=0",
      "spring.autoconfigure.exclude="
          + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
          + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration"
    })
class RunHistoryApiTest {

  /** 가장 오래된 실험의 시각. 뒤의 실험은 1분씩 늦고, 청약의 마지막 둘과 티켓 묶음은 각각 시각이 같다. */
  private static final OffsetDateTime FIRST = OffsetDateTime.parse("2027-01-01T00:00:00Z");

  /** 청약 완료 25건, 그 뒤에 티켓 예매 한 묶음 3건(실패가 섞임). 최신순은 이 순서를 뒤집은 것이다. */
  private static final List<RunDetail> RUNS = runs();

  private static final int TOTAL = 28;
  private static final int PAGE_SIZE = 20;

  @TestBean RunStore store;

  static RunStore store() {
    InMemoryRunStore store = new InMemoryRunStore();
    RUNS.forEach(store::save);
    return store;
  }

  @LocalServerPort int port;

  private final HttpClient http = HttpClient.newHttpClient();

  @Test
  void returnsNewestTwentyRunsWithoutParameters() throws Exception {
    JsonNode page = page("");

    assertThat(runIds(page)).isEqualTo(newestFirst().subList(0, PAGE_SIZE));
    assertThat(page.get("total").asInt()).isEqualTo(TOTAL);
    assertThat(page.get("page").asInt()).isZero();
    assertThat(page.get("size").asInt()).isEqualTo(PAGE_SIZE);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "scenario=subscription | 25",
        "scenario=ticketing | 3",
        "scenario=delivery | 0",
        "strategy=direct-db | 25",
        "strategy=no-lock | 3",
        "status=COMPLETED | 27",
        "status=FAILED | 1",
        "scenario=ticketing&status=COMPLETED | 2",
        "scenario=subscription&strategy=no-lock | 0",
        "scenario=&strategy=&status=&from=&to=&page= | 28",
      })
  void totalCountsOnlyMatchingRuns(String query, int expected) throws Exception {
    JsonNode page = page("?" + query);

    assertThat(page.get("total").asInt()).isEqualTo(expected);
    assertThat(page.get("items")).hasSize(Math.min(expected, PAGE_SIZE));
  }

  @Test
  void pagesThroughFilteredRuns() throws Exception {
    JsonNode second = page("?scenario=subscription&page=1");

    assertThat(runIds(second)).isEqualTo(newestFirst().subList(3 + PAGE_SIZE, TOTAL));
    assertThat(second.get("total").asInt()).isEqualTo(25);
    assertThat(second.get("page").asInt()).isEqualTo(1);
  }

  @Test
  void fromIsInclusiveAndToIsExclusive() throws Exception {
    String tenth = FIRST.plusMinutes(10).toString();
    String twelfth = FIRST.plusMinutes(12).toString();

    assertThat(runIds(page("?from=" + tenth + "&to=" + twelfth))).containsExactly(id(11), id(10));
    // 같은 순간을 다른 시간대로 적어도 결과가 같다.
    assertThat(runIds(page("?from=2027-01-01T09:10:00%2B09:00&to=2027-01-01T09:12:00%2B09:00")))
        .containsExactly(id(11), id(10));
  }

  @Test
  void statusFilterReturnsPartOfABatch() throws Exception {
    JsonNode page = page("?scenario=ticketing&status=COMPLETED");

    assertThat(runIds(page)).containsExactly(id(27), id(25));
    assertThat(page.get("items").valueStream().map(r -> r.get("batchId").asString()).distinct())
        .hasSize(1);
  }

  @ParameterizedTest
  @ValueSource(strings = {"size=1", "size=-5", "size=1000", "page=-3"})
  void alwaysReturnsTwentyPerPage(String query) throws Exception {
    JsonNode page = page("?" + query);

    assertThat(page.get("items")).hasSize(PAGE_SIZE);
    assertThat(page.get("size").asInt()).isEqualTo(PAGE_SIZE);
    assertThat(page.get("page").asInt()).isZero();
  }

  @ParameterizedTest
  @ValueSource(ints = {2, 107_374_183, Integer.MAX_VALUE})
  void pageBeyondTheEndIsEmpty(int number) throws Exception {
    JsonNode page = page("?page=" + number);

    assertThat(page.get("items")).isEmpty();
    assertThat(page.get("total").asInt()).isEqualTo(TOTAL);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "status=DONE",
        "status=completed",
        "from=2027-01-01",
        "to=yesterday",
        "page=x",
        "from=2027-01-01T00:00:00",
        "from=2027-01-01T09:00:00+09:00"
      })
  void rejectsMalformedFilters(String query) throws Exception {
    HttpResponse<String> response = get("?" + query);

    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
  }

  private JsonNode page(String query) throws Exception {
    HttpResponse<String> response = get(query);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JsonMapper.shared().readTree(response.body());
  }

  private HttpResponse<String> get(String query) throws Exception {
    URI uri = URI.create("http://127.0.0.1:" + port + "/api/runs" + query);
    return http.send(HttpRequest.newBuilder(uri).build(), HttpResponse.BodyHandlers.ofString());
  }

  private static List<String> runIds(JsonNode page) {
    return page.get("items").valueStream().map(run -> run.get("runId").asString()).toList();
  }

  private static List<String> newestFirst() {
    return RUNS.reversed().stream().map(run -> run.getRunId().toString()).toList();
  }

  private static String id(int index) {
    return RUNS.get(index).getRunId().toString();
  }

  private static List<RunDetail> runs() {
    UUID batchId = UUID.randomUUID();
    return IntStream.range(0, TOTAL)
        .mapToObj(index ->
            index < 25
                ? run(index, UUID.randomUUID(), "subscription", "intake", "direct-db", false)
                : run(index, batchId, "ticketing", "seat-hold", "no-lock", index == 26)
                    .batchIndex(index - 25))
        .toList();
  }

  private static RunDetail run(
      int index,
      UUID batchId,
      String scenarioId,
      String axisId,
      String strategyId,
      boolean failed) {
    StrategySelection strategy = new StrategySelection(axisId, strategyId);
    LoadSettings load = new LoadSettings(LoadMode.FIXED_RATE, LoadShape.RAMP_HOLD, 10, 0, 10);
    return new RunDetail(
        runId(index),
        batchId,
        scenarioId,
        strategy,
        failed ? RunState.FAILED : RunState.COMPLETED,
        "operator",
        FIRST.plusMinutes(minute(index)),
        new RunSettings("v", strategy, Map.of(), load),
        "v");
  }

  private static int minute(int index) {
    if (index < 23) {
      return index;
    }
    return index < 25 ? 23 : 25;
  }

  /** 티켓 묶음은 runId 순서를 batchIndex 와 반대로 둬서, batchIndex 가 먼저 쓰이는지 드러나게 한다. */
  private static UUID runId(int index) {
    return new UUID(0, index < 25 ? index + 1 : 100 - index);
  }
}
