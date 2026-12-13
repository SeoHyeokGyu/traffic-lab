package lab.traffic.subscription.internal;

import java.util.List;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.ValidationResult;
import org.springframework.stereotype.Component;

/** 공모주 청약 설정 항목 간 교차 검증기. */
@Component
class SettingsValidator {

  // TODO: 몰림 시작 시점 < 마감 시각 등 항목 간 제약 조건을 검사한다.
  ValidationResult validate(RunSettings runSettings) {
    return new ValidationResult(true, List.of());
  }
}
