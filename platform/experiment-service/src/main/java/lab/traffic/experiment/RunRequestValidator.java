package lab.traffic.experiment;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import lab.traffic.contract.model.Axis;
import lab.traffic.contract.model.CreateRunsRequest;
import lab.traffic.contract.model.FieldError;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.SettingDefinition;
import lab.traffic.contract.model.SettingOption;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.contract.model.ValidationResult;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.client.RestClientException;

/**
 * 실험을 대기열에 넣기 전의 설정 검사(계약 {@code POST /api/runs}, scenario-contract.md §2). 공통 범위와 manifest 항목 범위를
 * 모두 본 뒤, 통과했을 때만 대상 서비스의 {@code validate} 를 부른다.
 */
@Slf4j
final class RunRequestValidator {

  // 하한과 repeat 범위는 계약(contract.yaml)과 같다. 나머지 상한은 계약에 없어 플랫폼이 정한다. requestsPerSecond 상한은 기준 측정 뒤에
  // 정한다.
  private static final int MIN_VIRTUAL_USERS = 1;
  private static final int MAX_VIRTUAL_USERS = 5000;
  private static final int MIN_RAMP_SECONDS = 0;
  private static final int MAX_RAMP_SECONDS = 60;
  private static final int MIN_HOLD_SECONDS = 1;
  private static final int MAX_HOLD_SECONDS = 180;
  private static final int MIN_THINK_TIME_MILLIS = 0;
  private static final int MAX_THINK_TIME_MILLIS = 5000;
  private static final int MIN_REQUESTS_PER_SECOND = 1;
  private static final int MIN_REPEAT = 1;
  private static final int MAX_REPEAT = 5;

  private final ScenarioRegistryService scenarioRegistry;
  private final ScenarioClient scenarioClient;

  RunRequestValidator(ScenarioRegistryService scenarioRegistry, ScenarioClient scenarioClient) {
    this.scenarioRegistry = scenarioRegistry;
    this.scenarioClient = scenarioClient;
  }

  /** 통과하지 못하면 400, 대상 서비스의 {@code validate} 결과를 받지 못하면 503 을 던진다. */
  void validate(CreateRunsRequest request, Manifest manifest) {
    List<FieldError> errors = check(request, manifest);
    if (!errors.isEmpty()) {
      throw Problems.invalid(errors);
    }
    ValidationResult result = askScenario(request);
    if (!result.getValid()) {
      List<FieldError> reported = result.getErrors() == null ? List.of() : result.getErrors();
      throw Problems.invalid(reported.stream().filter(Objects::nonNull).toList());
    }
  }

  private ValidationResult askScenario(CreateRunsRequest request) {
    String scenarioId = request.getScenarioId();
    String targetUrl =
        scenarioRegistry
            .resolveServiceBaseUrl(scenarioId)
            .orElseThrow(() -> unavailable("대상 서비스 주소를 찾을 수 없습니다."));
    try {
      return scenarioClient
          .validate(targetUrl, request.getRun())
          .filter(result -> result.getValid() != null)
          .orElseThrow(() -> unavailable("대상 서비스가 검사 결과를 돌려주지 않았습니다."));
    } catch (RestClientException e) {
      log.warn("validate for {} failed: {}", scenarioId, e.getMessage());
      throw unavailable("대상 서비스가 응답하지 않거나 오류로 답했습니다.");
    }
  }

  private static ErrorResponseException unavailable(String reason) {
    return Problems.problem(HttpStatus.SERVICE_UNAVAILABLE, "실험 설정을 검사하지 못했습니다. " + reason);
  }

  static List<FieldError> check(CreateRunsRequest request, Manifest manifest) {
    List<FieldError> errors = new ArrayList<>();
    checkRange("repeat", request.getRepeat(), MIN_REPEAT, MAX_REPEAT, errors);
    RunSettings run = request.getRun();
    if (run == null) {
      errors.add(new FieldError("run", "실험 설정이 없습니다."));
      return errors;
    }
    require("manifestVersion", run.getManifestVersion(), errors);
    checkLoad(run.getLoad(), manifest, errors);
    checkSettings(run.getSettings(), manifest, checkStrategy(run, manifest, errors), errors);
    return errors;
  }

  private static void checkLoad(LoadSettings load, Manifest manifest, List<FieldError> errors) {
    if (load == null) {
      errors.add(new FieldError("load", "부하 설정이 없습니다."));
      return;
    }
    require("load.mode", load.getMode(), errors);
    require("load.shape", load.getShape(), errors);
    require("load.virtualUsers", load.getVirtualUsers(), errors);
    require("load.rampSeconds", load.getRampSeconds(), errors);
    require("load.holdSeconds", load.getHoldSeconds(), errors);

    LoadShape shape = load.getShape();
    if (shape != null && !manifest.getLoadShapes().contains(shape)) {
      errors.add(
          new FieldError("load.shape", "이 시나리오가 허용하는 부하 모양은 " + manifest.getLoadShapes() + "입니다."));
    } else if (shape == LoadShape.DEADLINE_SURGE && load.getMode() == LoadMode.FIXED_USERS) {
      errors.add(new FieldError("load.shape", "DEADLINE_SURGE는 FIXED_RATE에서만 쓸 수 있습니다."));
    }
    checkRange(
        "load.requestsPerSecond",
        load.getRequestsPerSecond(),
        MIN_REQUESTS_PER_SECOND,
        null,
        errors);
    checkRange(
        "load.virtualUsers", load.getVirtualUsers(), MIN_VIRTUAL_USERS, MAX_VIRTUAL_USERS, errors);
    checkRange(
        "load.rampSeconds", load.getRampSeconds(), MIN_RAMP_SECONDS, MAX_RAMP_SECONDS, errors);
    checkRange(
        "load.holdSeconds", load.getHoldSeconds(), MIN_HOLD_SECONDS, MAX_HOLD_SECONDS, errors);
    checkRange(
        "load.thinkTimeMillis",
        load.getThinkTimeMillis(),
        MIN_THINK_TIME_MILLIS,
        MAX_THINK_TIME_MILLIS,
        errors);
  }

  /**
   * @return 이 실험이 쓰는 전략: 고른 전략과 다른 축의 {@code fixedStrategyId}(5.1 의 RunPlanner 와 같은 규칙). 전략이 올바르지
   *     않으면 빈 집합
   */
  private static Set<String> checkStrategy(
      RunSettings run, Manifest manifest, List<FieldError> errors) {
    StrategySelection selected = run.getStrategy();
    if (selected == null) {
      errors.add(new FieldError("strategy", "전략이 없습니다."));
      return Set.of();
    }
    Optional<Axis> axis =
        manifest.getAxes().stream().filter(a -> a.getId().equals(selected.getAxisId())).findFirst();
    if (axis.isEmpty()) {
      errors.add(new FieldError("strategy.axisId", "모르는 비교 축입니다: " + selected.getAxisId()));
      return Set.of();
    }
    String strategyId = selected.getStrategyId();
    if (axis.get().getStrategies().stream().noneMatch(s -> s.getId().equals(strategyId))) {
      errors.add(
          new FieldError(
              "strategy.strategyId", axis.get().getId() + " 축에 없는 전략입니다: " + strategyId));
      return Set.of();
    }
    Set<String> used = new HashSet<>(Set.of(strategyId));
    for (Axis other : manifest.getAxes()) {
      if (other != axis.get()) {
        used.add(other.getFixedStrategyId());
      }
    }
    return used;
  }

  private static void checkSettings(
      Map<String, Object> values,
      Manifest manifest,
      Set<String> usedStrategies,
      List<FieldError> errors) {
    if (values == null) {
      errors.add(new FieldError("settings", "시나리오 설정이 없습니다. 바꿀 값이 없으면 빈 객체를 보냅니다."));
      return;
    }
    Set<String> unknown = new TreeSet<>(values.keySet());
    for (SettingDefinition definition : manifest.getSettings()) {
      unknown.remove(definition.getId());
      Object value = values.get(definition.getId());
      List<String> appliesTo = definition.getAppliesTo();
      boolean used =
          appliesTo == null
              || appliesTo.isEmpty()
              || appliesTo.stream().anyMatch(usedStrategies::contains);
      if (value != null && used) {
        settingError(definition, value)
            .ifPresent(message -> errors.add(new FieldError(definition.getId(), message)));
      }
    }
    unknown.forEach(id -> errors.add(new FieldError(id, "이 시나리오에 없는 설정입니다.")));
  }

  private static Optional<String> settingError(SettingDefinition definition, Object value) {
    return switch (definition.getType()) {
      case INTEGER ->
          // 대상 서비스와 부하 코드가 int 로 읽으므로 더 큰 정수도 받지 않는다.
          value instanceof Integer
              ? rangeError(definition, value)
              : Optional.of("정수(최대 " + Integer.MAX_VALUE + ")여야 합니다: " + value);
      case NUMBER ->
          value instanceof Number number && Double.isFinite(number.doubleValue())
              ? rangeError(definition, value)
              : Optional.of("숫자여야 합니다: " + value);
      case BOOLEAN ->
          value instanceof Boolean
              ? Optional.empty()
              : Optional.of("true 또는 false여야 합니다: " + value);
      case ENUM -> {
        List<String> allowed =
            definition.getOptions().stream().map(SettingOption::getValue).toList();
        yield allowed.contains(value)
            ? Optional.empty()
            : Optional.of("고를 수 있는 값은 " + allowed + "입니다: " + value);
      }
    };
  }

  private static Optional<String> rangeError(SettingDefinition definition, Object value) {
    BigDecimal number = new BigDecimal(value.toString());
    if (definition.getMinimum() != null
        && number.compareTo(BigDecimal.valueOf(definition.getMinimum())) < 0) {
      return Optional.of(plain(definition.getMinimum()) + " 이상이어야 합니다: " + value);
    }
    if (definition.getMaximum() != null
        && number.compareTo(BigDecimal.valueOf(definition.getMaximum())) > 0) {
      return Optional.of(plain(definition.getMaximum()) + " 이하여야 합니다: " + value);
    }
    return Optional.empty();
  }

  private static String plain(double limit) {
    return BigDecimal.valueOf(limit).stripTrailingZeros().toPlainString();
  }

  private static void require(String field, Object value, List<FieldError> errors) {
    if (value == null) {
      errors.add(new FieldError(field, "값이 없습니다."));
    }
  }

  /** 값이 없으면 보지 않는다. maximum 이 null 이면 상한이 없다. */
  private static void checkRange(
      String field, Integer value, int minimum, Integer maximum, List<FieldError> errors) {
    if (value == null) {
      return;
    }
    if (value < minimum) {
      errors.add(new FieldError(field, minimum + " 이상이어야 합니다: " + value));
    } else if (maximum != null && value > maximum) {
      errors.add(new FieldError(field, maximum + " 이하여야 합니다: " + value));
    }
  }
}
