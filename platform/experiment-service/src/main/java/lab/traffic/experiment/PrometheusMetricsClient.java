package lab.traffic.experiment;

import java.util.List;
import java.util.Map;
import org.springframework.web.client.RestClient;

/** Prometheus instant query API 로 값 하나를 읽는다. */
final class PrometheusMetricsClient {

  private final RestClient http;
  private final String prometheusUrl;

  PrometheusMetricsClient(RestClient http, String prometheusUrl) {
    this.http = http;
    this.prometheusUrl = prometheusUrl == null ? "" : prometheusUrl;
  }

  /** 주소가 비어 있으면 지표를 읽지 않는다. */
  boolean enabled() {
    return !prometheusUrl.isBlank();
  }

  /**
   * 첫 결과의 값. 시계열이 없거나 값이 유한하지 않으면(관측이 없는 백분위는 NaN 이다) null.
   *
   * @throws RuntimeException 응답을 받지 못했거나 성공 응답이 아니다. 값이 없는 것과 구분한다
   */
  Double query(String promql) {
    Map<?, ?> body =
        http.get()
            .uri(prometheusUrl + "/api/v1/query?query={q}", promql)
            .retrieve()
            .body(Map.class);
    if (body == null
        || !"success".equals(body.get("status"))
        || !(body.get("data") instanceof Map<?, ?> data)
        || !(data.get("result") instanceof List<?> results)) {
      throw new IllegalStateException("unexpected prometheus response: " + body);
    }
    if (results.isEmpty()
        || !(results.getFirst() instanceof Map<?, ?> series)
        || !(series.get("value") instanceof List<?> timeAndValue)
        || timeAndValue.size() < 2) {
      return null;
    }
    double value = parse(String.valueOf(timeAndValue.get(1)));
    return Double.isFinite(value) ? value : null;
  }

  /** Prometheus 는 무한대를 "+Inf" 로 적는다. */
  private static double parse(String value) {
    return value.endsWith("Inf") ? Double.POSITIVE_INFINITY : Double.parseDouble(value);
  }
}
