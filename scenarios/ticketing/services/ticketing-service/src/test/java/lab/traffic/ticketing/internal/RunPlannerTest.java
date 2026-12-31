package lab.traffic.ticketing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import lab.traffic.contract.model.FieldError;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.ticketing.db.HoldPoolProperties;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class RunPlannerTest {

  private final RunPlanner planner = planner(new LoadLimitProperties(200, 400, 100, 1000));

  @Test
  void fillsDefaultsAndTheFixedStrategyOfTheOtherAxis() {
    RunPlan plan = planner.plan(settings("entry", "no-queue", Map.of()));

    assertThat(plan)
        .isEqualTo(
            new RunPlan(
                "no-queue",
                "pessimistic-lock",
                500,
                Duration.ofSeconds(20),
                Duration.ofSeconds(3),
                null));
  }

  @Test
  void acceptsBothImplementedSeatHoldStrategies() {
    assertThat(planner.validate(settings("seat-hold", "no-lock", Map.of()))).isEmpty();
    assertThat(planner.validate(settings("seat-hold", "pessimistic-lock", Map.of()))).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({
    "entry, redis-queue",
    "entry, token-bucket",
    "seat-hold, optimistic-lock",
    "seat-hold, redis-lock"
  })
  void rejectsStrategiesThatAreNotImplementedYet(String axisId, String strategyId) {
    assertThat(planner.validate(settings(axisId, strategyId, Map.of())))
        .singleElement()
        .satisfies(error -> {
          assertThat(error.getField()).isEqualTo("strategy.strategyId");
          assertThat(error.getMessage()).contains("아직 구현하지 않은", strategyId);
        });
  }

  @Test
  void rejectsUnknownAxisStrategyAndMissingParts() {
    assertThat(fields(settings("payment", "no-lock", Map.of()))).containsExactly("strategy.axisId");
    // 다른 축의 전략
    assertThat(fields(settings("entry", "no-lock", Map.of())))
        .containsExactly("strategy.strategyId");
    assertThat(fields(new RunSettings("v", null, null, null))).containsExactly("strategy", "load");
  }

  @Test
  void seatCountMustBeBelowVirtualUsersOnlyWhenUsersAreFixed() {
    assertThat(fields(fixedUsers(100, 2000, Map.of("seatCount", 100))))
        .containsExactly("seatCount");
    assertThat(fields(fixedUsers(100, 2000, Map.of("seatCount", 99)))).isEmpty();
    // 초당 요청 수 고정에서 virtualUsers 는 상한이라 비교하지 않는다.
    assertThat(fields(settings("seat-hold", "no-lock", Map.of("seatCount", 1000)))).isEmpty();
  }

  @Test
  void holdTimeMustBeShorterThanTheRun() {
    assertThat(fields(settings("seat-hold", "no-lock", Map.of("holdSeconds", 60))))
        .containsExactly("holdSeconds");
    assertThat(fields(settings("seat-hold", "no-lock", Map.of("holdSeconds", 59)))).isEmpty();
  }

  @Test
  void paymentDelayMinimumMustNotExceedMaximum() {
    assertThat(fields(settings("seat-hold", "no-lock", Map.of("paymentDelayMinMillis", 3001))))
        .containsExactly("paymentDelayMinMillis");
    assertThat(fields(settings("seat-hold", "no-lock", Map.of("paymentDelayMinMillis", 3000))))
        .isEmpty();
  }

  @Test
  void lockWaitPlusPoolWaitMustStayBelowTheClientTimeout() {
    assertThat(fields(settings("seat-hold", "pessimistic-lock", Map.of("lockWaitSeconds", 6))))
        .containsExactly("lockWaitSeconds");
    assertThat(
            planner.plan(settings("seat-hold", "pessimistic-lock", Map.of("lockWaitSeconds", 5))))
        .extracting(RunPlan::lockWait)
        .isEqualTo(Duration.ofSeconds(5));
  }

  @Test
  void ignoresSettingsOfOtherStrategies() {
    var settings = settings("seat-hold", "no-lock", Map.of("lockWaitSeconds", 60));

    assertThat(planner.plan(settings).lockWait()).isEqualTo(Duration.ofSeconds(3));
  }

  @Test
  void checksRangeTypeAndOptionsOfEachSetting() {
    assertThat(
            fields(
                settings(
                    "seat-hold",
                    "no-lock",
                    Map.of(
                        "seatCount",
                        0,
                        "seatDistribution",
                        "back-heavy",
                        "holdSeconds",
                        "20",
                        "unpaidRatio",
                        101,
                        "dbPoolSize",
                        1.5))))
        .containsExactlyInAnyOrder(
            "seatCount", "seatDistribution", "holdSeconds", "unpaidRatio", "dbPoolSize");
  }

  @ParameterizedTest
  @CsvSource({"100, 3", "133, 2", "200, 1", "200, 0", "1, 399"})
  void acceptsArrivalRatesUpToTheLimits(int requestsPerSecond, int reselectLimit) {
    assertThat(planner.validate(fixedRate(requestsPerSecond, reselectLimit))).isEmpty();
  }

  /** 안내한 값으로 낮추면 두 상한을 모두 지켜야 한다. */
  @ParameterizedTest
  @CsvSource({
    "101, 3, 100",
    "300, 3, 100",
    "134, 2, 133",
    "201, 1, 200",
    "201, 0, 200",
    "2147483647, 0, 200",
    "2, 399, 1"
  })
  void rejectsArrivalRatesAboveTheLimitsAndTellsTheAllowedRate(
      int requestsPerSecond, int reselectLimit, int allowed) {
    assertThat(planner.validate(fixedRate(requestsPerSecond, reselectLimit)))
        .singleElement()
        .satisfies(error -> {
          assertThat(error.getField()).isEqualTo("load.requestsPerSecond");
          assertThat(error.getMessage()).contains(allowed + " 이하", ": " + requestsPerSecond);
        });
    assertThat(planner.validate(fixedRate(allowed, reselectLimit))).isEmpty();
  }

  @Test
  void missingArrivalRateIsCheckedAsTheRateTheLoadRunnerUses() {
    assertThat(planner.validate(fixedRate(null, 7))).isEmpty();
    assertThat(planner.validate(fixedRate(null, 8)))
        .singleElement()
        .satisfies(error -> {
          assertThat(error.getField()).isEqualTo("load.requestsPerSecond");
          assertThat(error.getMessage()).contains("44 이하", ": 50");
        });
  }

  /** 초당 1명으로도 넘으면 도착 수를 낮추라는 안내가 소용없다. */
  @ParameterizedTest
  @CsvSource({"1, 400, 399", "200, 2147483647, 1", "100, 400, 3"})
  void pointsAtReselectLimitWhenNoArrivalRateFits(
      int requestsPerSecond, int reselectLimit, int allowed) {
    assertThat(planner.validate(fixedRate(requestsPerSecond, reselectLimit)))
        .singleElement()
        .satisfies(error -> {
          assertThat(error.getField()).isEqualTo("reselectLimit");
          assertThat(error.getMessage()).contains(allowed + " 이하");
        });
  }

  @ParameterizedTest
  @CsvSource({"100, 2000, 3", "100, 1000, 3", "100, 2000, 7", "100, 1500, 5"})
  void acceptsFixedUsersUpToTheLimits(int virtualUsers, int thinkTimeMillis, int reselectLimit) {
    assertThat(planner.validate(fixedUsers(virtualUsers, thinkTimeMillis, reselectLimit)))
        .isEmpty();
  }

  @Test
  void rejectsTooManyFixedUsersAndTooShortThinkTime() {
    assertThat(planner.validate(fixedUsers(101, 2000, 3)))
        .singleElement()
        .satisfies(error -> {
          assertThat(error.getField()).isEqualTo("load.virtualUsers");
          assertThat(error.getMessage()).contains("100 이하", ": 101");
        });
    assertThat(planner.validate(fixedUsers(100, 999, 0)))
        .singleElement()
        .satisfies(error -> {
          assertThat(error.getField()).isEqualTo("load.thinkTimeMillis");
          assertThat(error.getMessage()).contains("1000 이상", ": 999");
        });
    assertThat(fields(fixedUsers(Integer.MAX_VALUE, 0, Integer.MAX_VALUE)))
        .containsExactly("load.thinkTimeMillis", "load.virtualUsers", "reselectLimit");
  }

  @Test
  void missingLoadValuesOfFixedUsersDoNotSlipThrough() {
    // LoadRunnerClient 는 비어 있는 요청 간격을 0 으로 보낸다.
    assertThat(fields(fixedUsers(100, null, 3))).containsExactly("load.thinkTimeMillis");
    // 인원이 없으면 기존 좌석 수 검사가 거절한다.
    assertThat(fields(fixedUsers(null, 2000, 3))).containsExactly("seatCount");
  }

  @ParameterizedTest
  @CsvSource({"100, 2000, 8, 7", "100, 1000, 4, 3", "100, 1500, 6, 5", "100, 5000, 2147483647, 19"})
  void rejectsReselectsThatPushFixedUsersOverTheHoldRate(
      int virtualUsers, int thinkTimeMillis, int reselectLimit, int allowed) {
    assertThat(planner.validate(fixedUsers(virtualUsers, thinkTimeMillis, reselectLimit)))
        .singleElement()
        .satisfies(error -> {
          assertThat(error.getField()).isEqualTo("reselectLimit");
          assertThat(error.getMessage()).contains(allowed + " 이하", ": " + reselectLimit);
        });
    assertThat(planner.validate(fixedUsers(virtualUsers, thinkTimeMillis, allowed))).isEmpty();
  }

  @Test
  void limitsHaveDefaultsAndCanBeRaisedByConfiguration() {
    var context = context();

    context.run(it -> {
      RunPlanner defaults = it.getBean(RunPlanner.class);
      assertThat(defaults.validate(fixedRate(100, 3))).isEmpty();
      assertThat(defaults.validate(fixedRate(101, 3))).isNotEmpty();
      assertThat(defaults.validate(fixedRate(201, 0))).isNotEmpty();
      assertThat(defaults.validate(fixedUsers(100, 1000, 3))).isEmpty();
      assertThat(defaults.validate(fixedUsers(101, 1000, 0))).isNotEmpty();
      assertThat(defaults.validate(fixedUsers(100, 999, 0))).isNotEmpty();
    });
    context
        .withPropertyValues(
            "ticketing.load-limit.max-requests-per-second=400",
            "ticketing.load-limit.max-hold-requests-per-second=1600",
            "ticketing.load-limit.max-virtual-users=200",
            "ticketing.load-limit.min-think-time-millis=500")
        .run(it -> {
          RunPlanner raised = it.getBean(RunPlanner.class);
          assertThat(raised.validate(fixedRate(400, 3))).isEmpty();
          assertThat(raised.validate(fixedRate(401, 0))).isNotEmpty();
          assertThat(raised.validate(fixedUsers(200, 500, 3))).isEmpty();
          assertThat(raised.validate(fixedUsers(201, 500, 0))).isNotEmpty();
        });
  }

  /** 한 번 고쳐 다시 냈는데 또 거절되지 않게, 넘은 값을 한꺼번에 알려 준다. */
  @Test
  void valuesToldTogetherPassTogether() {
    assertThat(planner.validate(fixedRate(300, 400)))
        .extracting(FieldError::getField, RunPlannerTest::toldValue)
        .containsExactly(tuple("load.requestsPerSecond", 200), tuple("reselectLimit", 1));
    assertThat(planner.validate(fixedRate(200, 1))).isEmpty();

    assertThat(planner.validate(fixedUsers(300, 500, 5)))
        .extracting(FieldError::getField, RunPlannerTest::toldValue)
        .containsExactly(
            tuple("load.thinkTimeMillis", 1000),
            tuple("load.virtualUsers", 100),
            tuple("reselectLimit", 3));
    assertThat(planner.validate(fixedUsers(100, 1000, 3))).isEmpty();
  }

  @Test
  void toldValuesAlsoPassWhenTheHoldLimitIsTheTightestOne() {
    var tight = planner(new LoadLimitProperties(200, 60, 5000, 1));

    assertThat(tight.validate(fixedRate(200, 100)))
        .extracting(FieldError::getField, RunPlannerTest::toldValue)
        .containsExactly(tuple("load.requestsPerSecond", 60), tuple("reselectLimit", 0));
    assertThat(tight.validate(fixedRate(60, 0))).isEmpty();

    assertThat(tight.validate(fixedUsers(100, 1000, 3)))
        .extracting(FieldError::getField, RunPlannerTest::toldValue)
        .containsExactly(tuple("load.virtualUsers", 60), tuple("reselectLimit", 0));
    assertThat(tight.validate(fixedUsers(60, 1000, 0))).isEmpty();

    // 한 명이 16ms 마다 보내도 초당 60건을 넘는다.
    assertThat(tight.validate(fixedUsers(100, 16, 0)))
        .first()
        .extracting(FieldError::getField, RunPlannerTest::toldValue)
        .containsExactly("load.thinkTimeMillis", 17);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "max-requests-per-second",
        "max-hold-requests-per-second",
        "max-virtual-users",
        "min-think-time-millis"
      })
  void doesNotStartWithALimitBelowOne(String name) {
    context()
        .withPropertyValues("ticketing.load-limit." + name + "=0")
        .run(it -> assertThat(it).hasFailed());
  }

  private static ApplicationContextRunner context() {
    return new ApplicationContextRunner()
        .withUserConfiguration(ScenarioManifest.class, RunPlanner.class)
        .withBean(
            HoldPoolProperties.class, () -> new HoldPoolProperties(10, Duration.ofSeconds(2)));
  }

  private static RunPlanner planner(LoadLimitProperties loadLimit) {
    return new RunPlanner(
        ScenarioManifest.manifest(), new HoldPoolProperties(10, Duration.ofSeconds(2)), loadLimit);
  }

  /** 오류 메시지가 바꾸라고 한 값. */
  private static int toldValue(FieldError error) {
    var matcher = Pattern.compile("(\\d+) (이하로|이상으로)").matcher(error.getMessage());
    assertThat(matcher.find()).as(error.getMessage()).isTrue();
    return Integer.parseInt(matcher.group(1));
  }

  private List<String> fields(RunSettings settings) {
    return planner.validate(settings).stream().map(FieldError::getField).toList();
  }

  private static RunSettings settings(
      String axisId, String strategyId, Map<String, Object> settings) {
    return new RunSettings(
        "2026-12-05.2",
        new StrategySelection(axisId, strategyId),
        new HashMap<>(settings),
        new LoadSettings(LoadMode.FIXED_RATE, LoadShape.RAMP_HOLD, 1000, 10, 60));
  }

  private static RunSettings fixedRate(Integer requestsPerSecond, int reselectLimit) {
    RunSettings result = settings("seat-hold", "no-lock", Map.of("reselectLimit", reselectLimit));
    result.getLoad().setRequestsPerSecond(requestsPerSecond);
    return result;
  }

  private static RunSettings fixedUsers(
      Integer virtualUsers, Integer thinkTimeMillis, Map<String, Object> settings) {
    RunSettings result = settings("seat-hold", "no-lock", settings);
    result
        .getLoad()
        .mode(LoadMode.FIXED_USERS)
        .virtualUsers(virtualUsers)
        .thinkTimeMillis(thinkTimeMillis);
    return result;
  }

  private static RunSettings fixedUsers(
      Integer virtualUsers, Integer thinkTimeMillis, int reselectLimit) {
    return fixedUsers(
        virtualUsers, thinkTimeMillis, Map.of("seatCount", 50, "reselectLimit", reselectLimit));
  }
}
