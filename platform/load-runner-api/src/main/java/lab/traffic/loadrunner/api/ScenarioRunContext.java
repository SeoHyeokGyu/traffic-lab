package lab.traffic.loadrunner.api;

import java.util.Map;
import java.util.UUID;

/** 단일 실험 실행 중 가상 사용자 시나리오 코드에 제공되는 실행 컨텍스트(결정 018). */
public interface ScenarioRunContext {

  /** 현재 실행 중인 실험의 고유 ID. */
  UUID runId();

  /** 실행 중인 시나리오 식별자(예: {@code subscription}). */
  String scenarioId();

  /** 선택된 비교 축 ID. */
  String axisId();

  /** 선택된 전략 ID. */
  String strategyId();

  /** 실험 실행 시 전달된 시나리오 세부 설정 맵. */
  Map<String, Object> settings();

  /** 지연·응답 분류가 자동 계측되는 HTTP 클라이언트. */
  MeasuredHttpClient http();

  /** 시나리오 고유 지표를 현재 1초 버킷에 기록한다. */
  void recordMetric(String metricId, double value);

  /** 시나리오 이벤트를 기록한다. */
  void recordEvent(String eventId, Map<String, String> attributes);

  /** 실험 중단(취소·킬 스위치·지속 시간 종료)이 요청되었는지 반환한다. */
  boolean isStopRequested();
}
