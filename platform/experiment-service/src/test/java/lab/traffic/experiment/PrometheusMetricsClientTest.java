package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

class PrometheusMetricsClientTest {

  @Test
  void sendsPromqlUnchangedAndReadsFirstValue() throws Exception {
    String promql = "1000 * histogram_quantile(0.95, sum by (le) (rate(x_bucket{a=\"b+c\"}[1m])))";
    try (FakePrometheus prometheus = new FakePrometheus().answer(query -> "12.5")) {
      assertThat(client(prometheus.baseUrl()).query(promql)).isEqualTo(12.5);
      assertThat(prometheus.queries()).containsExactly(promql);
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {FakePrometheus.EMPTY, "NaN", "+Inf", "-Inf"})
  void missingAndNonFiniteValuesAreNull(String value) throws Exception {
    try (FakePrometheus prometheus = new FakePrometheus().answer(query -> value)) {
      assertThat(client(prometheus.baseUrl()).query("x")).isNull();
    }
  }

  @Test
  void failureIsNotMistakenForMissingValue() throws Exception {
    try (FakePrometheus prometheus = new FakePrometheus().answer(query -> FakePrometheus.ERROR)) {
      assertThatThrownBy(() -> client(prometheus.baseUrl()).query("x"))
          .isInstanceOf(RestClientException.class);
    }
    assertThatThrownBy(() -> client("http://127.0.0.1:1").query("x"))
        .isInstanceOf(RestClientException.class);
  }

  @Test
  void blankUrlDisablesIt() {
    assertThat(client("").enabled()).isFalse();
    assertThat(client("http://prometheus:9090").enabled()).isTrue();
  }

  private static PrometheusMetricsClient client(String url) {
    return new PrometheusMetricsClient(RestClient.create(), url);
  }
}
