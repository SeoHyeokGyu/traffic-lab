package lab.traffic.ticketing.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import lab.traffic.contract.model.Axis;
import lab.traffic.contract.model.FieldError;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.SettingDefinition;
import lab.traffic.contract.model.SettingOption;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.ticketing.db.HoldPoolProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 실험 설정을 검사하고 {@link RunPlan} 으로 바꾼다. {@code validate} 와 {@code prepare} 가 같은 규칙을 쓴다. 항목별 범위는
 * experiment-service 가 먼저 보지만, {@code prepare} 를 직접 부르는 경우도 있어 여기서도 범위와 형식까지 본다.
 */
@Component
@EnableConfigurationProperties(LoadLimitProperties.class)
class RunPlanner {

  /**
   * 부하 생성기는 10초에 응답을 포기한다(HttpMeasuredClient). 커넥션 대기와 락 대기를 더한 값이 이보다 넉넉히 작아야 한다. 문장 하나가 락을 이어서
   * 기다리면 1초(HoldTransaction)가 더 걸릴 수 있어 길어도 8초다.
   */
  static final Duration REQUEST_WAIT_BUDGET = Duration.ofSeconds(7);

  /** 비워 둔 값 대신 실제로 실행되는 값. experiment-service 의 LoadRunnerClient 와 같아야 한다. */
  private static final int DEFAULT_REQUESTS_PER_SECOND = 50;

  private static final int DEFAULT_THINK_TIME_MILLIS = 0;

  private static final int MILLIS_PER_SECOND = 1000;

  private static final String ENTRY = "entry";
  private static final String SEAT_HOLD = "seat-hold";
  private static final String RESELECT_LIMIT = "reselectLimit";
  private static final Set<String> IMPLEMENTED = Set.of("no-queue", "no-lock", "pessimistic-lock");

  private final Manifest manifest;
  private final Duration poolWait;
  private final LoadLimitProperties loadLimit;

  RunPlanner(Manifest manifest, HoldPoolProperties holdPool, LoadLimitProperties loadLimit) {
    this.manifest = manifest;
    this.poolWait = holdPool.connectionTimeout();
    this.loadLimit = loadLimit;
  }

  List<FieldError> validate(RunSettings settings) {
    List<FieldError> errors = new ArrayList<>();
    checkStrategy(settings.getStrategy(), errors);
    if (settings.getLoad() == null) {
      errors.add(new FieldError("load", "부하 설정이 없다"));
    }
    if (!errors.isEmpty()) {
      return errors;
    }
    checkEachSetting(settings, errors);
    // 항목 하나하나가 맞아야 항목끼리의 조건을 볼 수 있다.
    if (errors.isEmpty()) {
      checkRelations(settings, errors);
    }
    return errors;
  }

  /** 검사를 통과하지 못하면 400 을 던진다. */
  RunPlan plan(RunSettings settings) {
    List<FieldError> errors = validate(settings);
    if (!errors.isEmpty()) {
      throw Problems.invalid(errors);
    }
    return toPlan(settings);
  }

  private void checkStrategy(StrategySelection selected, List<FieldError> errors) {
    if (selected == null) {
      errors.add(new FieldError("strategy", "전략이 없다"));
      return;
    }
    Axis axis =
        manifest.getAxes().stream()
            .filter(a -> a.getId().equals(selected.getAxisId()))
            .findFirst()
            .orElse(null);
    if (axis == null) {
      errors.add(new FieldError("strategy.axisId", "모르는 비교 축이다: " + selected.getAxisId()));
      return;
    }
    String strategyId = selected.getStrategyId();
    if (axis.getStrategies().stream().noneMatch(s -> s.getId().equals(strategyId))) {
      errors.add(
          new FieldError("strategy.strategyId", axis.getId() + " 축에 없는 전략이다: " + strategyId));
    } else if (!IMPLEMENTED.contains(strategyId)) {
      errors.add(new FieldError("strategy.strategyId", "아직 구현하지 않은 전략이다: " + strategyId));
    }
  }

  private void checkEachSetting(RunSettings settings, List<FieldError> errors) {
    RunPlan strategies = strategiesOnly(settings.getStrategy());
    for (SettingDefinition definition : manifest.getSettings()) {
      Object value = valueOf(settings, definition);
      if (value != null && strategies.isCoveredBy(definition.getAppliesTo())) {
        String error = settingError(definition, value);
        if (error != null) {
          errors.add(new FieldError(definition.getId(), error));
        }
      }
    }
  }

  private static String settingError(SettingDefinition definition, Object value) {
    if (definition.getType() == SettingDefinition.TypeEnum.ENUM) {
      List<String> allowed = definition.getOptions().stream().map(SettingOption::getValue).toList();
      return allowed.contains(value) ? null : "고를 수 있는 값은 " + allowed + " 이다: " + value;
    }
    if (!(value instanceof Integer number)) {
      return "정수여야 한다: " + value;
    }
    if (definition.getMinimum() != null && number < definition.getMinimum()) {
      return "%d 이상이어야 한다: %d".formatted(definition.getMinimum().longValue(), number);
    }
    if (definition.getMaximum() != null && number > definition.getMaximum()) {
      return "%d 이하여야 한다: %d".formatted(definition.getMaximum().longValue(), number);
    }
    return null;
  }

  private void checkRelations(RunSettings settings, List<FieldError> errors) {
    RunPlan plan = toPlan(settings);
    LoadSettings load = settings.getLoad();
    // 초당 요청 수 고정에서 virtualUsers 는 인원이 아니라 상한이다(결정 008). 도착 인원과 비교할 값이 아니다.
    if (load.getMode() == LoadMode.FIXED_USERS
        && (load.getVirtualUsers() == null || plan.seatCount() >= load.getVirtualUsers())) {
      errors.add(
          new FieldError(
              "seatCount",
              "가상 사용자 수(%s)보다 작아야 한다: %d".formatted(load.getVirtualUsers(), plan.seatCount())));
    }
    if (load.getHoldSeconds() == null || plan.holdTime().toSeconds() >= load.getHoldSeconds()) {
      errors.add(
          new FieldError(
              "holdSeconds",
              "실험 지속 시간(load.holdSeconds %s초)보다 짧아야 한다: %d초"
                  .formatted(load.getHoldSeconds(), plan.holdTime().toSeconds())));
    }
    int minDelay = intSetting(settings, "paymentDelayMinMillis");
    int maxDelay = intSetting(settings, "paymentDelayMaxMillis");
    if (minDelay > maxDelay) {
      errors.add(
          new FieldError(
              "paymentDelayMinMillis", "최대(%dms)보다 클 수 없다: %dms".formatted(maxDelay, minDelay)));
    }
    if (poolWait.plus(plan.lockWait()).compareTo(REQUEST_WAIT_BUDGET) > 0) {
      errors.add(
          new FieldError(
              "lockWaitSeconds",
              "커넥션 대기 %d초를 더해 %d초를 넘지 않아야 한다(부하 생성기가 10초에 포기한다): %d초"
                  .formatted(
                      poolWait.toSeconds(),
                      REQUEST_WAIT_BUDGET.toSeconds(),
                      plan.lockWait().toSeconds())));
    }
    int reselectLimit = intSetting(settings, RESELECT_LIMIT);
    if (load.getMode() == LoadMode.FIXED_USERS) {
      checkFixedUsersLoad(load, reselectLimit, errors);
    } else {
      checkFixedRateLoad(load, reselectLimit, errors);
    }
  }

  /** 한 사람이 {@code reselectLimit} 번까지 다시 고르므로 도착 수와 점유 요청 수를 함께 제한한다. 알려 준 값으로 모두 바꾸면 통과해야 한다. */
  private void checkFixedRateLoad(LoadSettings load, int reselectLimit, List<FieldError> errors) {
    int requested =
        Objects.requireNonNullElse(load.getRequestsPerSecond(), DEFAULT_REQUESTS_PER_SECOND);
    int maxHolds = loadLimit.maxHoldRequestsPerSecond();
    int maxRate = Math.min(loadLimit.maxRequestsPerSecond(), maxHolds);
    long allowedRate = Math.min(maxRate, maxHolds / (1L + reselectLimit));
    // 초당 1명으로도 넘으면 도착 수를 낮춰서는 풀리지 않는다. 다시 고르는 횟수를 낮추게 한다.
    boolean tooManyReselects = allowedRate < 1;
    if (tooManyReselects) {
      allowedRate = maxRate;
    }
    if (requested > allowedRate) {
      errors.add(
          new FieldError(
              "load.requestsPerSecond",
              "%d 이하로 낮춰야 한다(최대 %d, 다시 고르는 것까지 점유 요청 초당 최대 %d건): %d"
                  .formatted(allowedRate, loadLimit.maxRequestsPerSecond(), maxHolds, requested)));
    }
    if (tooManyReselects) {
      long rate = Math.max(1, Math.min(requested, allowedRate));
      errors.add(
          new FieldError(
              RESELECT_LIMIT,
              "%d 이하로 낮춰야 한다(초당 %d명일 때 점유 요청 초당 최대 %d건): %d"
                  .formatted(maxHolds / rate - 1, rate, maxHolds, reselectLimit)));
    }
  }

  /**
   * 응답이 바로 온다고 보고, 요청 간격마다 모두가 {@code reselectLimit} 번까지 다시 고르는 경우를 센다. 알려 준 값으로 모두 바꾸면 통과해야 한다.
   */
  private void checkFixedUsersLoad(LoadSettings load, int reselectLimit, List<FieldError> errors) {
    if (load.getVirtualUsers() == null) {
      return; // 좌석 수 검사가 이미 거절했다.
    }
    int maxHolds = loadLimit.maxHoldRequestsPerSecond();

    int thinkTimeMillis =
        Objects.requireNonNullElse(load.getThinkTimeMillis(), DEFAULT_THINK_TIME_MILLIS);
    // 한 명이 한 번씩만 골라도 점유 요청 상한을 넘는 간격은 받지 않는다.
    int minThinkTime =
        Math.max(loadLimit.minThinkTimeMillis(), Math.ceilDiv(MILLIS_PER_SECOND, maxHolds));
    if (thinkTimeMillis < minThinkTime) {
      errors.add(
          new FieldError(
              "load.thinkTimeMillis",
              "%d 이상으로 늘려야 한다: %d".formatted(minThinkTime, thinkTimeMillis)));
      thinkTimeMillis = minThinkTime;
    }

    // 요청 간격 한 번 동안 허용하는 점유 요청 수. 초 단위로 먼저 나누면 1500ms 가 1초로 잘린다.
    long holdsPerInterval = (long) maxHolds * thinkTimeMillis / MILLIS_PER_SECOND;
    long users = load.getVirtualUsers();
    long maxUsers = Math.min(loadLimit.maxVirtualUsers(), holdsPerInterval);
    if (users > maxUsers) {
      errors.add(
          new FieldError(
              "load.virtualUsers",
              "%d 이하로 낮춰야 한다(좌석 수는 그보다 작아야 한다): %d".formatted(maxUsers, users)));
      users = maxUsers;
    }

    if (users * (1L + reselectLimit) > holdsPerInterval) {
      errors.add(
          new FieldError(
              RESELECT_LIMIT,
              "%d 이하로 낮춰야 한다(가상 사용자 %d명, 요청 간격 %dms일 때 점유 요청 초당 최대 %d건): %d"
                  .formatted(
                      holdsPerInterval / users - 1,
                      users,
                      thinkTimeMillis,
                      maxHolds,
                      reselectLimit)));
    }
  }

  private RunPlan toPlan(RunSettings settings) {
    RunPlan strategies = strategiesOnly(settings.getStrategy());
    SettingDefinition lockWait = definition("lockWaitSeconds");
    // 이 전략에 적용되지 않는 값은 설정에 있어도 쓰지 않는다.
    Object lockWaitSeconds =
        strategies.isCoveredBy(lockWait.getAppliesTo())
            ? valueOf(settings, lockWait)
            : lockWait.getDefaultValue();
    return new RunPlan(
        strategies.entryStrategy(),
        strategies.seatHoldStrategy(),
        intSetting(settings, "seatCount"),
        Duration.ofSeconds(intSetting(settings, "holdSeconds")),
        Duration.ofSeconds((int) lockWaitSeconds),
        (Integer) valueOf(settings, definition("dbPoolSize")));
  }

  private RunPlan strategiesOnly(StrategySelection selected) {
    return new RunPlan(
        strategyOf(ENTRY, selected),
        strategyOf(SEAT_HOLD, selected),
        0,
        Duration.ZERO,
        Duration.ZERO,
        null);
  }

  private String strategyOf(String axisId, StrategySelection selected) {
    if (axisId.equals(selected.getAxisId())) {
      return selected.getStrategyId();
    }
    return manifest.getAxes().stream()
        .filter(axis -> axis.getId().equals(axisId))
        .map(Axis::getFixedStrategyId)
        .findFirst()
        .orElseThrow();
  }

  private int intSetting(RunSettings settings, String id) {
    return (int) valueOf(settings, definition(id));
  }

  private SettingDefinition definition(String id) {
    return manifest.getSettings().stream()
        .filter(definition -> definition.getId().equals(id))
        .findFirst()
        .orElseThrow(() -> new IllegalStateException("manifest 에 없는 설정이다: " + id));
  }

  private static Object valueOf(RunSettings settings, SettingDefinition definition) {
    Map<String, Object> values = settings.getSettings();
    Object value = values == null ? null : values.get(definition.getId());
    return value == null ? definition.getDefaultValue() : value;
  }
}
