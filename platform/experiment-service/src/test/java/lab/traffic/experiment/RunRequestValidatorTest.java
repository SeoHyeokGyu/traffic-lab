package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import lab.traffic.contract.model.Axis;
import lab.traffic.contract.model.CreateRunsRequest;
import lab.traffic.contract.model.FieldError;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.SettingDefinition;
import lab.traffic.contract.model.Strategy;
import lab.traffic.contract.model.StrategySelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.json.JsonMapper;

/** 공통 범위와 manifest 항목 검사. 대상 서비스의 validate 와 HTTP 응답은 RunsApiTest 가 본다. */
class RunRequestValidatorTest {

  private final Manifest ticketing = manifest(FakeScenarioServer.TICKETING_MANIFEST);

  @Test
  void acceptsRequestWithEmptySettingsAndNoRequestsPerSecond() {
    assertThat(RunRequestValidator.check(request(Map.of()), ticketing)).isEmpty();
  }

  @Test
  void acceptsMeasurementScriptExampleBody() {
    // infra/measure/run-experiments.sh 의 표준 프로필
    Manifest sample = manifest(FakeScenarioServer.TICKETING_MANIFEST);
    sample.setAxes(
        List.of(
            new Axis(
                "greeting", "인사", List.of(new Strategy("hello", "인사", "", true, false)), "hello")));
    sample.setSettings(List.of());
    LoadSettings load =
        new LoadSettings(LoadMode.FIXED_RATE, LoadShape.RAMP_HOLD, 1000, 10, 60)
            .requestsPerSecond(50);
    var request =
        new CreateRunsRequest(
            "sample",
            new RunSettings(
                "2026-12-05.1", new StrategySelection("greeting", "hello"), Map.of(), load),
            1);

    assertThat(RunRequestValidator.check(request, sample)).isEmpty();
  }

  @Test
  void missingSectionsAreReportedTogether() {
    CreateRunsRequest noRun = request(Map.of());
    noRun.setRun(null);
    CreateRunsRequest emptyRun = request(Map.of());
    emptyRun.getRun().setStrategy(null);
    emptyRun.getRun().setLoad(null);
    emptyRun.getRun().setSettings(null);
    emptyRun.getRun().setManifestVersion(null);

    assertThat(fields(noRun)).containsExactly("run");
    assertThat(fields(emptyRun))
        .containsExactlyInAnyOrder("manifestVersion", "strategy", "load", "settings");
  }

  @Test
  void missingRequiredLoadValuesAreRejected() {
    CreateRunsRequest request = request(Map.of());
    request.getRun().setLoad(new LoadSettings(null, null, null, null, null));

    assertThat(fields(request))
        .containsExactlyInAnyOrder(
            "load.mode", "load.shape", "load.virtualUsers", "load.rampSeconds", "load.holdSeconds");
  }

  @ParameterizedTest
  @CsvSource({
    "virtualUsers, 1, 5000",
    "rampSeconds, 0, 60",
    "holdSeconds, 1, 180",
    "thinkTimeMillis, 0, 5000"
  })
  void loadValuesAreAcceptedOnlyWithinBounds(String field, int minimum, int maximum) {
    assertThat(fields(withLoad(field, minimum))).isEmpty();
    assertThat(fields(withLoad(field, maximum))).isEmpty();
    assertThat(fields(withLoad(field, minimum - 1))).containsExactly("load." + field);
    assertThat(fields(withLoad(field, maximum + 1))).containsExactly("load." + field);
  }

  @Test
  void requestsPerSecondHasOnlyMinimum() {
    assertThat(fields(withLoad("requestsPerSecond", 0))).containsExactly("load.requestsPerSecond");
    assertThat(fields(withLoad("requestsPerSecond", 1_000_000))).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({"0, false", "1, true", "5, true", "6, false"})
  void repeatIsLimited(int repeat, boolean accepted) {
    List<String> fields = fields(request(Map.of()).repeat(repeat));

    assertThat(fields).isEqualTo(accepted ? List.of() : List.of("repeat"));
  }

  @Test
  void missingRepeatStillMeansOne() {
    assertThat(fields(request(Map.of()).repeat(null))).isEmpty();
  }

  @Test
  void deadlineSurgeNeedsFixedRate() {
    Manifest subscription = manifest(FakeScenarioServer.SUBSCRIPTION_MANIFEST);
    CreateRunsRequest request = request(Map.of());
    request.getRun().setStrategy(new StrategySelection("intake", "direct-db"));
    request.getRun().getLoad().setShape(LoadShape.DEADLINE_SURGE);
    assertThat(RunRequestValidator.check(request, subscription)).isEmpty();

    request.getRun().getLoad().setMode(LoadMode.FIXED_USERS);

    assertThat(RunRequestValidator.check(request, subscription))
        .extracting(FieldError::getField)
        .containsExactly("load.shape");
  }

  @Test
  void shapeMustBeOfferedByManifest() {
    CreateRunsRequest request = request(Map.of());
    request.getRun().getLoad().setShape(LoadShape.DEADLINE_SURGE);

    assertThat(fields(request)).containsExactly("load.shape");
  }

  @Test
  void unknownAxisAndStrategyAreRejected() {
    CreateRunsRequest axis = request(Map.of());
    axis.getRun().setStrategy(new StrategySelection("nope", "no-lock"));
    CreateRunsRequest strategy = request(Map.of());
    // 다른 축의 전략이다.
    strategy.getRun().setStrategy(new StrategySelection("seat-hold", "no-queue"));

    assertThat(fields(axis)).containsExactly("strategy.axisId");
    assertThat(fields(strategy)).containsExactly("strategy.strategyId");
  }

  @Test
  void settingsAreCheckedAgainstManifestDefinitions() {
    Map<String, Object> settings = new HashMap<>();
    settings.put("typo", 1);
    settings.put("seatCount", "500");
    settings.put("holdSeconds", 0);
    settings.put("unpaidRatio", 101);
    settings.put("reselectLimit", 1.5);
    // 대상 서비스는 int 로 읽는다.
    settings.put("paymentDelayMaxMillis", 10_000_000_000L);
    settings.put("seatDistribution", "random");
    settings.put("dbPoolSize", null);

    assertThat(fields(request(settings)))
        .containsExactlyInAnyOrder(
            "typo",
            "seatCount",
            "holdSeconds",
            "unpaidRatio",
            "reselectLimit",
            "paymentDelayMaxMillis",
            "seatDistribution");
  }

  @Test
  void numberAndBooleanSettingsAreTypeChecked() {
    ticketing.setSettings(
        List.of(
            new SettingDefinition("ratio", "비율", SettingDefinition.TypeEnum.NUMBER).maximum(0.5),
            new SettingDefinition("flag", "켜기", SettingDefinition.TypeEnum.BOOLEAN)));

    assertThat(fields(request(Map.of("ratio", 0.5, "flag", true)))).isEmpty();
    assertThat(fields(request(Map.of("ratio", 0.51, "flag", "true"))))
        .containsExactlyInAnyOrder("ratio", "flag");
    // JSON 의 1e400 은 무한대로 읽힌다.
    assertThat(fields(request(Map.of("ratio", Double.POSITIVE_INFINITY)))).containsExactly("ratio");
  }

  @Test
  void settingsOfUnusedStrategiesAreNotChecked() {
    // seat-hold 를 고르면 entry 축은 fixedStrategyId(no-queue)다. redis-queue 와 pessimistic-lock 항목은 쓰지
    // 않는다.
    Map<String, Object> settings = Map.of("admitPerSecond", 0, "lockWaitSeconds", 0);

    assertThat(fields(request(settings))).isEmpty();
  }

  @Test
  void settingsOfOtherAxisFixedStrategyAreChecked() {
    // entry 를 고르면 seat-hold 축은 pessimistic-lock 으로 고정돼 lockWaitSeconds 를 쓴다.
    CreateRunsRequest request = request(Map.of("admitPerSecond", 0, "lockWaitSeconds", 0));
    request.getRun().setStrategy(new StrategySelection("entry", "redis-queue"));

    assertThat(fields(request)).containsExactlyInAnyOrder("admitPerSecond", "lockWaitSeconds");
  }

  @Test
  void commonAndManifestErrorsAreCollectedTogether() {
    CreateRunsRequest request = request(Map.of("holdSeconds", 0)).repeat(6);
    request.getRun().getLoad().setHoldSeconds(181);

    assertThat(fields(request))
        .containsExactlyInAnyOrder("repeat", "load.holdSeconds", "holdSeconds");
  }

  // --- helpers ---

  private List<String> fields(CreateRunsRequest request) {
    return RunRequestValidator.check(request, ticketing).stream()
        .map(FieldError::getField)
        .toList();
  }

  private static CreateRunsRequest withLoad(String field, int value) {
    CreateRunsRequest request = request(Map.of());
    LoadSettings load = request.getRun().getLoad();
    Map<String, Consumer<Integer>> setters =
        Map.of(
            "requestsPerSecond", load::setRequestsPerSecond,
            "virtualUsers", load::setVirtualUsers,
            "rampSeconds", load::setRampSeconds,
            "holdSeconds", load::setHoldSeconds,
            "thinkTimeMillis", load::setThinkTimeMillis);
    setters.get(field).accept(value);
    return request;
  }

  private static CreateRunsRequest request(Map<String, Object> settings) {
    return new CreateRunsRequest(
        "ticketing",
        new RunSettings(
            "2026-12-05.2",
            new StrategySelection("seat-hold", "no-lock"),
            settings,
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.RAMP_HOLD, 10, 0, 1)),
        1);
  }

  private static Manifest manifest(String path) {
    try {
      return JsonMapper.shared().readValue(Files.readString(Path.of(path)), Manifest.class);
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }
}
