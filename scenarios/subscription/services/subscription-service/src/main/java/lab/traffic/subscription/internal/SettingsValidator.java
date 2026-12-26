package lab.traffic.subscription.internal;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import lab.traffic.contract.model.Axis;
import lab.traffic.contract.model.FieldError;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.ValidationResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * 공모주 청약 설정 항목 간 교차 검증기.
 *
 * <p>manifest 의 단일 범위(minimum/maximum) 검증 외에 항목끼리의 선후·대소 관계를 검사한다.
 */
@Component
@RequiredArgsConstructor
class SettingsValidator {

  private final ScenarioManifest scenarioManifest;

  /** 전략 축·전략 ID 유효성과 수치 항목 간 대소/선후 관계를 검증한다. */
  ValidationResult validate(RunSettings runSettings) {
    List<FieldError> errors = new ArrayList<>();
    if (runSettings == null) {
      errors.add(new FieldError("runSettings", "설정 값이 비어 있습니다."));
      return new ValidationResult(false, errors);
    }

    validateStrategySelection(runSettings, errors);

    Map<String, Object> settings =
        runSettings.getSettings() == null ? Map.of() : runSettings.getSettings();
    long totalShares = longValue(settings, "totalShares", 10_000L);
    long maxSharesPerUser = longValue(settings, "maxSharesPerUser", 100L);
    long normalRps = longValue(settings, "normalRps", 50L);
    long peakRps = longValue(settings, "peakRps", 500L);
    long surgeStart = longValue(settings, "surgeStartBeforeDeadlineSeconds", 20L);
    long deadlineSeconds = longValue(settings, "deadlineSeconds", 60L);

    if (totalShares < 1) {
      errors.add(new FieldError("totalShares", "공모 수량은 1 이상이어야 합니다."));
    }
    if (maxSharesPerUser < 1) {
      errors.add(new FieldError("maxSharesPerUser", "1인 청약 한도는 1 이상이어야 합니다."));
    }
    if (peakRps < normalRps) {
      errors.add(new FieldError("peakRps", "최고 초당 요청 수는 평소 초당 요청 수보다 크거나 같아야 합니다."));
    }
    if (surgeStart >= deadlineSeconds) {
      errors.add(new FieldError("surgeStartBeforeDeadlineSeconds", "몰림 시작 시점은 마감 시각보다 짧아야 합니다."));
    }

    return new ValidationResult(errors.isEmpty(), errors);
  }

  /** manifest 에 정의된 비교 축과 전략 ID 가 존재하는지 확인한다. */
  private void validateStrategySelection(RunSettings runSettings, List<FieldError> errors) {
    if (runSettings.getStrategy() == null) {
      errors.add(new FieldError("strategy", "전략 선택이 비어 있습니다."));
      return;
    }
    Manifest manifest = scenarioManifest.find().orElse(null);
    if (manifest == null) {
      return;
    }
    String axisId = runSettings.getStrategy().getAxisId();
    String strategyId = runSettings.getStrategy().getStrategyId();
    Axis axis =
        manifest.getAxes().stream()
            .filter(candidate -> candidate.getId().equals(axisId))
            .findFirst()
            .orElse(null);
    if (axis == null) {
      errors.add(new FieldError("strategy.axisId", "알 수 없는 비교 축입니다: " + axisId));
      return;
    }
    boolean strategyExists =
        axis.getStrategies().stream().anyMatch(strategy -> strategy.getId().equals(strategyId));
    if (!strategyExists) {
      errors.add(new FieldError("strategy.strategyId", "알 수 없는 전략입니다: " + strategyId));
    }
  }

  /** 설정 맵에서 정수 값을 파싱하며 누락·형식 오류 시 기본값을 사용한다. */
  private static long longValue(Map<String, Object> settings, String key, long defaultValue) {
    Object raw = settings.get(key);
    if (raw instanceof Number number) {
      return number.longValue();
    }
    if (raw instanceof String text && !text.isBlank()) {
      try {
        return Long.parseLong(text.trim());
      } catch (NumberFormatException ignored) {
        return defaultValue;
      }
    }
    return defaultValue;
  }
}
