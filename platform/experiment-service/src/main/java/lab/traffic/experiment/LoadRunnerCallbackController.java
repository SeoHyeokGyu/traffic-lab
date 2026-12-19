package lab.traffic.experiment;

import jakarta.validation.Valid;
import java.util.UUID;
import lab.traffic.contract.model.MetricSample;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** load-runner 가 control 네트워크를 통해 1초 단위 집계와 종료 알림을 보내는 내부 콜백 API. */
@RestController
@RequestMapping("/internal/load-runner/runs")
@RequiredArgsConstructor
class LoadRunnerCallbackController {

  private final ExperimentOrchestrator orchestrator;

  @PostMapping("/{runId}/metrics")
  ResponseEntity<Void> receiveMetrics(
      @PathVariable UUID runId, @Valid @RequestBody MetricSample sample) {
    orchestrator.acceptLoadRunnerMetrics(runId, sample);
    return ResponseEntity.ok().build();
  }

  @PostMapping("/{runId}/complete")
  ResponseEntity<Void> complete(@PathVariable UUID runId) {
    orchestrator.markLoadRunnerComplete(runId);
    return ResponseEntity.ok().build();
  }
}
