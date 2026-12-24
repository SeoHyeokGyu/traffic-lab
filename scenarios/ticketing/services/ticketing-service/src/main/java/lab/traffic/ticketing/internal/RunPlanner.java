package lab.traffic.ticketing.internal;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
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
import org.springframework.stereotype.Component;

/**
 * 실험 설정을 검사하고 {@link RunPlan} 으로 바꾼다. {@code validate} 와 {@code prepare} 가 같은 규칙을 쓴다. 지금
 * experiment-service 는 {@code validate} 도 항목별 범위 검사도 하지 않으므로(계약은 플랫폼이 한다고 적는다) 범위와 형식까지 여기서 본다.
 */
@Component
class RunPlanner {

  /**
   * 부하 생성기는 10초에 응답을 포기한다(HttpMeasuredClient). 커넥션 대기와 락 대기를 더한 값이 이보다 넉넉히 작아야 한다. 문장 하나가 락을 이어서
   * 기다리면 1초(HoldTransaction)가 더 걸릴 수 있어 길어도 8초다.
   */
  static final Duration REQUEST_WAIT_BUDGET = Duration.ofSeconds(7);

  private static final String ENTRY = "entry";
  private static final String SEAT_HOLD = "seat-hold";
  private static final Set<String> IMPLEMENTED = Set.of("no-queue", "no-lock", "pessimistic-lock");

  private final Manifest manifest;
  private final Duration poolWait;

  RunPlanner(Manifest manifest, HoldPoolProperties holdPool) {
    this.manifest = manifest;
    this.poolWait = holdPool.connectionTimeout();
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
