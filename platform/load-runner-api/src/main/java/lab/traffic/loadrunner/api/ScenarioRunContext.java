package lab.traffic.loadrunner.api;

import java.util.Map;
import java.util.UUID;

/**
 * 단일 실험 실행 중 가상 사용자 시나리오 코드에 제공되는 실행 컨텍스트(결정 018).
 */
public interface ScenarioRunContext {

    UUID runId();

    String scenarioId();

    String axisId();

    String strategyId();

    Map<String, Object> settings();

    MeasuredHttpClient http();

    void recordMetric(String metricId, double value);

    void recordEvent(String eventId, Map<String, String> attributes);

    boolean isStopRequested();
}
