package lab.traffic.ticketing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

class RunPlannerTest {

  private final RunPlanner planner =
      new RunPlanner(
          ScenarioManifest.manifest(), new HoldPoolProperties(10, Duration.ofSeconds(2)));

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
        .satisfies(
            error -> {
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
    assertThat(fields(settings(Map.of("seatCount", 1000), LoadMode.FIXED_USERS)))
        .containsExactly("seatCount");
    assertThat(fields(settings(Map.of("seatCount", 999), LoadMode.FIXED_USERS))).isEmpty();
    // 초당 요청 수 고정에서 virtualUsers 는 상한이라 비교하지 않는다.
    assertThat(fields(settings(Map.of("seatCount", 1000), LoadMode.FIXED_RATE))).isEmpty();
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

  private List<String> fields(RunSettings settings) {
    return planner.validate(settings).stream().map(FieldError::getField).toList();
  }

  private static RunSettings settings(
      String axisId, String strategyId, Map<String, Object> settings) {
    return new RunSettings(
        "2026-12-05.2",
        new StrategySelection(axisId, strategyId),
        new HashMap<>(settings),
        new LoadSettings(LoadMode.FIXED_USERS, LoadShape.RAMP_HOLD, 1000, 10, 60));
  }

  private static RunSettings settings(Map<String, Object> settings, LoadMode mode) {
    RunSettings result = settings("seat-hold", "no-lock", settings);
    result.getLoad().setMode(mode);
    return result;
  }
}
