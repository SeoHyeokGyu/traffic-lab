package lab.traffic.experiment;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * experiment-service 의 외부 호출 · 상태 흐름 시간 설정. 계약(scenario-contract.md §2)은 상태 조회를 1초마다 한다.
 *
 * @param loadRunnerUrl load-runner 제어 API 주소 (control 네트워크)
 * @param connectTimeout 대상 서비스 · load-runner 연결 제한 시간
 * @param readTimeout 대상 서비스 · load-runner 응답 제한 시간
 * @param pollInterval prepare · status · postprocess · verify · reset 상태 조회 간격
 * @param prepareTimeout PREPARING 데이터 준비 제한 시간
 * @param postprocessTimeout 시나리오 설정에 후처리 제한 시간이 없을 때 쓰는 값
 * @param runningGrace RUNNING 제한 시간 = 부하 시간(rampSeconds + holdSeconds) + 이 값
 * @param verifyGrace VERIFYING 에서 장애를 해제한 뒤 진행 중인 처리를 기다리는 시간(기능 명세 §4.2)
 * @param verifyTimeout 정합성 검증 제한 시간
 * @param resetTimeout 종료 뒤 데이터 정리(reset) 대기 제한 시간
 * @param abandonedCleanupTimeout 다시 뜬 뒤 끝나지 않은 실험을 정리할 때 대상 서비스가 Eureka 에 보이기를 기다리는 시간
 * @param prometheusUrl 대상 서비스 지표를 읽는 Prometheus 주소. 비우면 읽지 않는다
 * @param serverMetricsInterval 부하 중에 서버 지표를 다시 읽는 간격
 * @param settledMetricsTimeout 요약 전에 마지막 서버 지표를 읽는 전체 제한 시간. 종료 상태가 이만큼 늦을 수 있다
 */
@ConfigurationProperties("experiment")
public record ExperimentProperties(
    @DefaultValue("http://load-runner:8080") String loadRunnerUrl,
    @DefaultValue("2s") Duration connectTimeout,
    @DefaultValue("10s") Duration readTimeout,
    @DefaultValue("1s") Duration pollInterval,
    @DefaultValue("2m") Duration prepareTimeout,
    @DefaultValue("2m") Duration postprocessTimeout,
    @DefaultValue("30s") Duration runningGrace,
    @DefaultValue("30s") Duration verifyGrace,
    @DefaultValue("1m") Duration verifyTimeout,
    @DefaultValue("1m") Duration resetTimeout,
    @DefaultValue("2m") Duration abandonedCleanupTimeout,
    @DefaultValue("http://prometheus:9090") String prometheusUrl,
    @DefaultValue("5s") Duration serverMetricsInterval,
    @DefaultValue("3s") Duration settledMetricsTimeout) {

  public ExperimentProperties {
    loadRunnerUrl = stripTrailingSlash(loadRunnerUrl);
    prometheusUrl = prometheusUrl == null ? "" : stripTrailingSlash(prometheusUrl);
  }

  private static String stripTrailingSlash(String url) {
    return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
  }
}
