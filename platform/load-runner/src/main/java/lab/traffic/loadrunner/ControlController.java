package lab.traffic.loadrunner;

import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** experiment-service 가 control 네트워크를 통해 부하 실행을 제어하는 API. */
@RestController
@RequestMapping("/control/runs")
@RequiredArgsConstructor
class ControlController {

  private final LoadEngine loadEngine;

  @PostMapping("/{runId}/start")
  ResponseEntity<Map<String, Object>> start(
      @PathVariable UUID runId, @RequestBody LoadEngine.StartLoadRequest request) {
    LoadEngine.StartLoadRequest normalized =
        new LoadEngine.StartLoadRequest(
            runId,
            request.scenarioId(),
            request.axisId(),
            request.strategyId(),
            request.mode(),
            request.shape(),
            request.requestsPerSecond(),
            request.virtualUsers(),
            request.rampSeconds(),
            request.holdSeconds(),
            request.thinkTimeMillis(),
            request.settings());
    loadEngine.start(normalized);
    return ResponseEntity.accepted().body(Map.of("runId", runId, "running", true));
  }

  @PostMapping("/{runId}/stop")
  ResponseEntity<Map<String, Object>> stop(@PathVariable UUID runId) {
    loadEngine.stop(runId);
    return ResponseEntity.ok(Map.of("runId", runId, "running", loadEngine.isRunning(runId)));
  }

  @GetMapping("/{runId}")
  ResponseEntity<Map<String, Object>> status(@PathVariable UUID runId) {
    return ResponseEntity.ok(Map.of("runId", runId, "running", loadEngine.isRunning(runId)));
  }
}
