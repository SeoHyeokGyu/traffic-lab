package lab.traffic.experiment;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import lab.traffic.contract.model.MetricDefinition;
import lab.traffic.contract.model.MetricSample;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.client.RestClient;

/**
 * Prometheus instant query API 로 대상 서비스 CPU · DB 커넥션 풀 · 시나리오 지표를 조회해 {@link MetricSample} 을 보강한다.
 *
 * <p>best-effort 로 동작하며 Prometheus 주소가 비어 있거나 일시적으로 응답하지 않아도 실험 진행에는 영향을 주지 않는다.
 */
@Slf4j
final class PrometheusMetricsClient {

  private final RestClient http;
  private final String prometheusUrl;

  PrometheusMetricsClient(RestClient http, String prometheusUrl) {
    this.http = http;
    this.prometheusUrl = prometheusUrl == null ? "" : prometheusUrl;
  }

  void enrich(StoredRun stored, MetricSample sample) {
    if (prometheusUrl.isBlank() || stored.scenario() == null) {
      return;
    }
    String scenarioId = stored.detail().getScenarioId();
    String eurekaApp = scenarioId.toUpperCase(Locale.ROOT) + "-SERVICE";
    String runId = stored.detail().getRunId().toString();

    if (sample.getTargetCpu() == null) {
      Double cpu = queryScalar("process_cpu_usage{eureka_app=\"" + eurekaApp + "\"}");
      if (cpu != null) {
        sample.setTargetCpu(cpu);
      }
    }

    if (sample.getDbActiveConnections() == null) {
      Double activeConns =
          queryScalar("hikaricp_connections_active{eureka_app=\"" + eurekaApp + "\"}");
      if (activeConns != null) {
        sample.setDbActiveConnections(activeConns.intValue());
      }
    }

    List<MetricDefinition> definitions = stored.scenario().getManifest().getMetrics();
    if (definitions == null || definitions.isEmpty()) {
      return;
    }

    Map<String, Double> scenarioMap =
        sample.getScenario() == null ? new HashMap<>() : new HashMap<>(sample.getScenario());
    for (MetricDefinition def : definitions) {
      String id = def.getId();
      if (scenarioMap.get(id) != null) {
        continue;
      }
      Double value = queryScalar(id + "{run_id=\"" + runId + "\"}");
      if (value == null) {
        value =
            queryScalar(
                id + "_sum{run_id=\"" + runId + "\"} / " + id + "_count{run_id=\"" + runId + "\"}");
      }
      if (value != null && Double.isFinite(value)) {
        scenarioMap.put(id, value);
      }
    }
    sample.setScenario(scenarioMap);
  }

  private Double queryScalar(String promql) {
    try {
      Map<?, ?> body =
          http.get()
              .uri(prometheusUrl + "/api/v1/query?query={q}", promql)
              .retrieve()
              .body(Map.class);
      if (body == null || !"success".equals(body.get("status"))) {
        return null;
      }
      Object dataObj = body.get("data");
      if (!(dataObj instanceof Map<?, ?> data)) {
        return null;
      }
      Object resultObj = data.get("result");
      if (!(resultObj instanceof List<?> results) || results.isEmpty()) {
        return null;
      }
      Object first = results.getFirst();
      if (!(first instanceof Map<?, ?> entry)) {
        return null;
      }
      Object valueObj = entry.get("value");
      if (!(valueObj instanceof List<?> pair) || pair.size() < 2) {
        return null;
      }
      double parsed = Double.parseDouble(String.valueOf(pair.get(1)));
      return Double.isFinite(parsed) ? parsed : null;
    } catch (Exception e) {
      log.debug("prometheus query failed for {}: {}", promql, e.getMessage());
      return null;
    }
  }
}
