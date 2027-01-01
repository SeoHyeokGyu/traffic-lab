package lab.traffic.experiment;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lab.traffic.contract.model.CreateRunsRequest;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.RunBatch;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunPage;
import lab.traffic.contract.model.RunState;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.format.annotation.DateTimeFormat.ISO;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 실험 생성 · 목록 · 상세 · 취소 · 지표 · 실시간 SSE API. */
@RestController
@RequestMapping("/api/runs")
@RequiredArgsConstructor
class RunsController {

  private final ExperimentOrchestrator orchestrator;
  private final RunSseHub sseHub;

  @PostMapping
  ResponseEntity<RunBatch> createRuns(@RequestBody CreateRunsRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED).body(orchestrator.createRuns(request));
  }

  @GetMapping
  RunPage listRuns(
      @RequestParam(required = false) String scenario,
      @RequestParam(required = false) String strategy,
      @RequestParam(required = false) RunState status,
      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) OffsetDateTime from,
      @RequestParam(required = false) @DateTimeFormat(iso = ISO.DATE_TIME) OffsetDateTime to,
      @RequestParam(defaultValue = "0") int page) {
    return orchestrator.listRuns(new RunFilter(scenario, strategy, status, from, to), page);
  }

  @GetMapping("/{runId}")
  ResponseEntity<RunDetail> getRun(@PathVariable UUID runId) {
    return orchestrator
        .getRun(runId)
        .map(ResponseEntity::ok)
        .orElseGet(() -> ResponseEntity.notFound().build());
  }

  @PostMapping("/{runId}/cancel")
  ResponseEntity<RunDetail> cancelRun(@PathVariable UUID runId) {
    return ResponseEntity.accepted().body(orchestrator.cancelRun(runId));
  }

  @GetMapping("/{runId}/metrics")
  List<MetricSample> getRunMetrics(@PathVariable UUID runId) {
    return orchestrator.getRunMetrics(runId);
  }

  @GetMapping(path = "/{runId}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
  SseEmitter streamRun(
      @PathVariable UUID runId,
      @RequestHeader(value = "Last-Event-ID", required = false) String lastEventIdHeader,
      @RequestParam(value = "lastEventId", required = false) String lastEventIdParam) {
    Integer afterSecond =
        parseSecond(lastEventIdHeader != null ? lastEventIdHeader : lastEventIdParam);
    return sseHub.subscribe(
        runId,
        orchestrator.currentStateEvent(runId),
        orchestrator.getRunMetrics(runId),
        afterSecond,
        orchestrator.isTerminal(runId));
  }

  @DeleteMapping("/{runId}")
  ResponseEntity<Void> deleteRun(@PathVariable UUID runId) {
    orchestrator.deleteRun(runId);
    return ResponseEntity.noContent().build();
  }

  private static Integer parseSecond(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    try {
      return Integer.parseInt(raw.trim());
    } catch (NumberFormatException ignored) {
      return null;
    }
  }
}
