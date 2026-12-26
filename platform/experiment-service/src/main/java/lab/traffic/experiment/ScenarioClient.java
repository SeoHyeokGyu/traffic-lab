package lab.traffic.experiment;

import java.util.Optional;
import java.util.UUID;
import lab.traffic.contract.model.FaultCondition;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunStatus;
import lab.traffic.contract.model.ValidationResult;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;

/**
 * 시나리오 계약 {@code validate} 와 {@code /internal/scenario/runs/{runId}/...} 호출. 기다리기와 판정은 RunExecutor
 * 가 한다.
 */
final class ScenarioClient {

  /** 202 + 상태 조회로 진행하는 작업(scenario-contract.md §2). */
  enum Task {
    PREPARE("prepare"),
    POSTPROCESS("postprocess"),
    VERIFY("verify"),
    RESET("reset");

    private final String path;

    Task(String path) {
      this.path = path;
    }
  }

  private final RestClient http;

  ScenarioClient(RestClient http) {
    this.http = http;
  }

  /** 200 이 아니거나 본문이 없으면 빈 값. 4xx · 5xx 와 네트워크 오류는 RestClientException 이다. */
  Optional<ValidationResult> validate(String baseUrl, RunSettings settings) {
    ResponseEntity<ValidationResult> response =
        http.post()
            .uri(baseUrl + "/internal/scenario/validate")
            .body(settings)
            .retrieve()
            .toEntity(ValidationResult.class);
    return response.getStatusCode() == HttpStatus.OK
        ? Optional.ofNullable(response.getBody())
        : Optional.empty();
  }

  void start(String baseUrl, UUID runId, Task task, Object body) {
    var request = http.post().uri(runUrl(baseUrl, runId, task.path));
    if (body != null) {
      request.body(body);
    }
    request.retrieve().toBodilessEntity();
  }

  /** GET 상태 조회. 검증은 VerifyStatus, 나머지는 TaskStatus 다. */
  <T> T taskStatus(String baseUrl, UUID runId, Task task, Class<T> type) {
    return http.get().uri(runUrl(baseUrl, runId, task.path)).retrieve().body(type);
  }

  RunStatus runStatus(String baseUrl, UUID runId) {
    return http.get().uri(runUrl(baseUrl, runId, "status")).retrieve().body(RunStatus.class);
  }

  void applyFault(String baseUrl, UUID runId, FaultCondition fault) {
    http.put().uri(runUrl(baseUrl, runId, "faults")).body(fault).retrieve().toBodilessEntity();
  }

  void clearFaults(String baseUrl, UUID runId) {
    http.delete().uri(runUrl(baseUrl, runId, "faults")).retrieve().toBodilessEntity();
  }

  private static String runUrl(String baseUrl, UUID runId, String path) {
    return baseUrl + "/internal/scenario/runs/" + runId + "/" + path;
  }
}
