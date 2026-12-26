package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** 실제 application.yml 로 띄운 서버에 HTTP 로 실험을 등록한다. DB 없이 돌도록 저장소만 메모리로 바꾼다. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "CONFIG_SERVER_IMPORT=optional:configserver:",
      "spring.cloud.config.enabled=false",
      "eureka.client.enabled=false",
      "management.server.port=0",
      "spring.autoconfigure.exclude="
          + "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,"
          + "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration",
      "experiment.read-timeout=500ms",
      "experiment.poll-interval=20ms",
      "experiment.verify-grace=0s"
    })
class RunsApiTest {

  private static final String VALID = "{\"valid\":true,\"errors\":[]}";
  private static final JsonMapper JSON = JsonMapper.shared();
  private static final FakeScenarioServer TICKETING = server(FakeScenarioServer.TICKETING_MANIFEST);
  private static final FakeScenarioServer SUBSCRIPTION =
      server(FakeScenarioServer.SUBSCRIPTION_MANIFEST);

  @DynamicPropertySource
  static void targets(DynamicPropertyRegistry registry) {
    registry.add("experiment.scenario-urls.ticketing", TICKETING::baseUrl);
    registry.add("experiment.scenario-urls.subscription", SUBSCRIPTION::baseUrl);
    registry.add("experiment.load-runner-url", TICKETING::baseUrl);
  }

  @TestBean RunStore store;

  static RunStore store() {
    return new InMemoryRunStore();
  }

  @LocalServerPort int port;
  @Autowired ExperimentOrchestrator orchestrator;

  private final HttpClient http = HttpClient.newHttpClient();
  private long runsBefore;
  private long validatesBefore;

  @BeforeEach
  void setUp() {
    TICKETING.validateResponse(200, VALID).delay("/validate", 0).onRequest(request -> {});
    runsBefore = orchestrator.listRuns(0, 1).getTotal();
    validatesBefore = validateCalls();
  }

  @AfterEach
  void releaseKillSwitch() {
    orchestrator.releaseKillSwitch();
  }

  @AfterAll
  static void closeServers() {
    TICKETING.close();
    SUBSCRIPTION.close();
  }

  static Stream<String[]> everyStrategy() throws IOException {
    return Stream.of(
            FakeScenarioServer.TICKETING_MANIFEST, FakeScenarioServer.SUBSCRIPTION_MANIFEST)
        .flatMap(
            path ->
                read(path)
                    .get("axes")
                    .valueStream()
                    .flatMap(
                        axis ->
                            axis.get("strategies")
                                .valueStream()
                                .map(
                                    strategy ->
                                        new String[] {
                                          path,
                                          axis.get("id").asString(),
                                          strategy.get("id").asString()
                                        })));
  }

  @ParameterizedTest
  @MethodSource("everyStrategy")
  void acceptsBodySentByNewRunPage(String manifest, String axisId, String strategyId)
      throws Exception {
    HttpResponse<String> response = post(screenBody(manifest, axisId, strategyId));

    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    assertThat(JSON.readTree(response.body()).get("runs")).hasSize(1);
  }

  @Test
  void rejectsWholeBatchWithFieldErrorsAndDoesNotCallValidate() throws Exception {
    ObjectNode body = ticketingBody().put("repeat", 3);
    ((ObjectNode) body.at("/run/load")).put("holdSeconds", 181);
    ((ObjectNode) body.at("/run/settings")).put("holdSeconds", 0);

    JsonNode problem = problem(post(body), 400);

    assertThat(problem.get("errors").valueStream().map(e -> e.get("field").asString()))
        .containsExactlyInAnyOrder("load.holdSeconds", "holdSeconds");
    assertThat(problem.get("errors").valueStream().map(e -> e.get("message").asString()))
        .allSatisfy(message -> assertThat(message).isNotBlank());
    assertThat(problem.get("detail").asString()).contains("load.holdSeconds: ");
    assertNothingRegistered();
    assertThat(validateCalls()).isEqualTo(validatesBefore);
  }

  @Test
  void returnsErrorsOfScenarioValidate() throws Exception {
    TICKETING.validateResponse(
        200,
        "{\"valid\":false,\"errors\":[{\"field\":\"seatCount\",\"message\":\"가상 사용자 수보다 작아야 한다\"}]}");

    JsonNode problem = problem(post(ticketingBody().put("repeat", 2)), 400);

    assertThat(problem.at("/errors/0/field").asString()).isEqualTo("seatCount");
    assertThat(problem.at("/errors/0/message").asString()).isEqualTo("가상 사용자 수보다 작아야 한다");
    assertThat(problem.get("detail").asString()).isEqualTo("seatCount: 가상 사용자 수보다 작아야 한다");
    assertNothingRegistered();
    assertThat(validateCalls()).isEqualTo(validatesBefore + 1);
  }

  @Test
  void sendsRunSettingsToScenarioValidate() throws Exception {
    ObjectNode body = ticketingBody();

    assertThat(post(body).statusCode()).isEqualTo(201);

    assertThat(JSON.readTree(TICKETING.lastValidateRequest())).isEqualTo(body.get("run"));
  }

  @Test
  void invalidWithNullErrorEntryIsStillRejected() throws Exception {
    TICKETING.validateResponse(200, "{\"valid\":false,\"errors\":[null]}");

    assertThat(problem(post(ticketingBody()), 400).get("detail").asString()).isNotBlank();
    assertNothingRegistered();
  }

  @Test
  void invalidWithoutErrorsIsStillRejected() throws Exception {
    TICKETING.validateResponse(200, "{\"valid\":false,\"errors\":[]}");

    assertThat(problem(post(ticketingBody()), 400).get("detail").asString()).isNotBlank();
    assertNothingRegistered();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {"500|{}", "404|{}", "204|", "202|" + VALID, "200|{}", "200|<html>"})
  void unusableValidateResponseIsServiceUnavailable(int status, String body) throws Exception {
    TICKETING.validateResponse(status, body == null ? "" : body);

    assertThat(problem(post(ticketingBody()), 503).get("detail").asString()).isNotBlank();
    assertNothingRegistered();
  }

  @Test
  void silentValidateIsServiceUnavailable() throws Exception {
    TICKETING.delay("/validate", 1_500);

    assertThat(problem(post(ticketingBody()), 503).get("detail").asString()).isNotBlank();
    assertNothingRegistered();
  }

  @Test
  void killSwitchConflictCarriesDetail() throws Exception {
    orchestrator.engageKillSwitch();

    assertThat(problem(post(ticketingBody()), 409).get("detail").asString()).contains("킬 스위치");
    assertNothingRegistered();
  }

  @Test
  void killSwitchEngagedDuringValidateStillBlocksRegistration() throws Exception {
    TICKETING.onRequest(
        request -> {
          if ("POST validate".equals(request)) {
            orchestrator.engageKillSwitch();
          }
        });

    assertThat(problem(post(ticketingBody()), 409).get("detail").asString()).contains("킬 스위치");
    assertNothingRegistered();
  }

  @Test
  void unknownOrMissingScenarioIsRejected() throws Exception {
    assertThat(
            problem(post(ticketingBody().put("scenarioId", "nope")), 400).get("detail").asString())
        .contains("nope");
    ObjectNode missing = ticketingBody();
    missing.remove("scenarioId");
    problem(post(missing), 400);
    assertNothingRegistered();
  }

  // --- helpers ---

  private void assertNothingRegistered() {
    assertThat(orchestrator.listRuns(0, 1).getTotal()).isEqualTo(runsBefore);
  }

  private static long validateCalls() {
    return TICKETING.requests().stream().filter("POST validate"::equals).count();
  }

  private static JsonNode problem(HttpResponse<String> response, int status) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(response.headers().firstValue("Content-Type").orElse(""))
        .startsWith("application/problem+json");
    JsonNode problem = JSON.readTree(response.body());
    assertThat(problem.get("status").asInt()).isEqualTo(status);
    return problem;
  }

  private HttpResponse<String> post(JsonNode body) throws Exception {
    return http.send(request(body), HttpResponse.BodyHandlers.ofString());
  }

  private HttpRequest request(JsonNode body) {
    return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/runs"))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
        .build();
  }

  private static ObjectNode ticketingBody() {
    return screenBody(FakeScenarioServer.TICKETING_MANIFEST, "seat-hold", "no-lock");
  }

  /** NewRunPage.tsx 의 handleSubmit 과 같은 모양: 숨긴 항목까지 기본값이 있는 모든 설정, 화면의 부하 기본값. */
  private static ObjectNode screenBody(String manifestPath, String axisId, String strategyId) {
    JsonNode manifest = read(manifestPath);
    ObjectNode settings = JSON.createObjectNode();
    for (JsonNode definition : manifest.get("settings")) {
      if (definition.has("defaultValue")) {
        settings.set(definition.get("id").asString(), definition.get("defaultValue"));
      }
    }
    ObjectNode run = JSON.createObjectNode();
    run.set("manifestVersion", manifest.get("version"));
    run.putObject("strategy").put("axisId", axisId).put("strategyId", strategyId);
    run.set("settings", settings);
    run.putObject("load")
        .put("mode", "FIXED_RATE")
        .put("requestsPerSecond", 200)
        .put("virtualUsers", 300)
        .put("rampSeconds", 10)
        .put("holdSeconds", 60)
        .put("thinkTimeMillis", 0)
        .set("shape", manifest.get("loadShapes").get(0));
    ObjectNode body = JSON.createObjectNode();
    body.set("scenarioId", manifest.get("scenarioId"));
    body.put("repeat", 1);
    body.set("run", run);
    body.set("faults", JSON.valueToTree(List.of()));
    return body;
  }

  private static JsonNode read(String path) {
    try {
      return JSON.readTree(Files.readString(Path.of(path)));
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static FakeScenarioServer server(String manifestPath) {
    try {
      return new FakeScenarioServer(manifestPath);
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
