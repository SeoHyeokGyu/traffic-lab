package lab.traffic.ticketing.internal;

import java.time.Duration;
import java.util.List;

/**
 * 검사를 마친 실험 설정. 고르지 않은 축은 그 축의 고정 전략으로 채워 두 축의 전략이 늘 있다.
 *
 * @param dbPoolSize 정하지 않았으면 null (서비스 기본값)
 */
public record RunPlan(
    String entryStrategy,
    String seatHoldStrategy,
    int seatCount,
    Duration holdTime,
    Duration lockWait,
    Integer dbPoolSize) {

  /** manifest 의 {@code appliesTo} 가 이 실험의 전략을 포함하는지. 비어 있으면 모든 전략이다(contract.yaml). */
  boolean isCoveredBy(List<String> appliesTo) {
    return appliesTo == null
        || appliesTo.isEmpty()
        || appliesTo.contains(entryStrategy)
        || appliesTo.contains(seatHoldStrategy);
  }
}
