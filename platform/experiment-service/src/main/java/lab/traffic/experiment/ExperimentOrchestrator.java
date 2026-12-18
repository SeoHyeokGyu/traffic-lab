package lab.traffic.experiment;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lab.traffic.contract.model.CreateRunsRequest;
import lab.traffic.contract.model.EndReason;
import lab.traffic.contract.model.KillSwitch;
import lab.traffic.contract.model.LatencyPercentiles;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.Phase;
import lab.traffic.contract.model.RunBatch;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunPage;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.RunStateEvent;
import lab.traffic.contract.model.RunStatus;
import lab.traffic.contract.model.RunSummary;
import lab.traffic.contract.model.ScenarioDetail;
import lab.traffic.contract.model.SummaryMetrics;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.TaskStatus;
import lab.traffic.contract.model.VerifyStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;
import org.springframework.web.client.RestClient;

/** 실험 대기열 · 실행 수명주기 · load-runner 제어 · 대상 서비스 계약 호출을 총괄하는 오케스트레이터. */
@Component
public class ExperimentOrchestrator {

  private final ScenarioRegistryService scenarioRegistry;
  private final RunSseHub sseHub;
  private final RestClient restClient;
  private final String loadRunnerBaseUrl;

  private final Map<UUID, StoredRun> runs = new ConcurrentHashMap<>();
  private final BlockingQueue<UUID> queue = new LinkedBlockingQueue<>();
  private final AtomicReference<KillSwitch> killSwitch =
      new AtomicReference<>(new KillSwitch(false));

  public ExperimentOrchestrator(
      ScenarioRegistryService scenarioRegistry,
      RunSseHub sseHub,
      @Value("${experiment.load-runner-url:http://load-runner:8080}") String loadRunnerBaseUrl) {
    this.scenarioRegistry = scenarioRegistry;
    this.sseHub = sseHub;
    this.restClient = RestClient.builder().build();
    this.loadRunnerBaseUrl =
        loadRunnerBaseUrl.endsWith("/")
            ? loadRunnerBaseUrl.substring(0, loadRunnerBaseUrl.length() - 1)
            : loadRunnerBaseUrl;
    Thread.ofVirtual().name("experiment-worker").start(this::processQueue);
  }

  public RunBatch createRuns(CreateRunsRequest request) {
    if (Boolean.TRUE.equals(killSwitch.get().getEngaged())) {
      throw problem(HttpStatus.CONFLICT, "킬 스위치가 켜져 있어 새 실험을 등록할 수 없습니다.");
    }
    ScenarioDetail scenario =
        scenarioRegistry
            .getScenario(request.getScenarioId())
            .orElseThrow(
                () ->
                    problem(
                        HttpStatus.BAD_REQUEST, "실행 가능한 시나리오가 아닙니다: " + request.getScenarioId()));

    UUID batchId = UUID.randomUUID();
    int repeat = Math.max(1, request.getRepeat() == null ? 1 : request.getRepeat());
    List<RunSummary> summaries = new ArrayList<>(repeat);

    for (int i = 0; i < repeat; i++) {
      UUID runId = UUID.randomUUID();
      OffsetDateTime now = OffsetDateTime.now();
      RunSettings settings = request.getRun();
      RunDetail detail =
          new RunDetail(
                  runId,
                  batchId,
                  request.getScenarioId(),
                  settings.getStrategy(),
                  RunState.QUEUED,
                  "operator",
                  now,
                  settings,
                  scenario.getManifest().getVersion())
              .batchIndex(i)
              .queuePosition(queue.size() + 1)
              .faults(request.getFaults() == null ? List.of() : request.getFaults());
      StoredRun stored = new StoredRun(detail, scenario);
      runs.put(runId, stored);
      queue.offer(runId);
      summaries.add(toSummary(detail));
    }
    return new RunBatch(batchId, summaries);
  }

  public RunPage listRuns(int page, int size) {
    List<RunSummary> all =
        runs.values().stream()
            .map(r -> toSummary(r.detail()))
            .sorted(Comparator.comparing(RunSummary::getCreatedAt).reversed())
            .toList();
    int from = Math.min(all.size(), Math.max(0, page) * size);
    int to = Math.min(all.size(), from + size);
    return new RunPage(all.subList(from, to), page, size, all.size());
  }

  public Optional<RunDetail> getRun(UUID runId) {
    StoredRun stored = runs.get(runId);
    return stored == null ? Optional.empty() : Optional.of(stored.detail());
  }

  public List<MetricSample> getRunMetrics(UUID runId) {
    StoredRun stored = runs.get(runId);
    if (stored == null) {
      throw problem(HttpStatus.NOT_FOUND, "실험을 찾을 수 없습니다: " + runId);
    }
    return List.copyOf(stored.samples());
  }

  public RunDetail cancelRun(UUID runId) {
    StoredRun stored = runs.get(runId);
    if (stored == null) {
      throw problem(HttpStatus.NOT_FOUND, "실험을 찾을 수 없습니다: " + runId);
    }
    RunState state = stored.detail().getState();
    if (state != RunState.QUEUED && state != RunState.PREPARING && state != RunState.RUNNING) {
      throw problem(HttpStatus.CONFLICT, "취소할 수 없는 상태입니다: " + state);
    }
    stored.cancelRequested().set(true);
    if (state == RunState.QUEUED) {
      queue.remove(runId);
      transitionTerminal(
          stored,
          RunState.CANCELLED,
          endReason(EndReason.CodeEnum.CANCELLED_BY_USER, "사용자가 대기 중인 실험을 취소했습니다."));
    } else if (state == RunState.RUNNING) {
      stopLoadRunner(runId);
    }
    return stored.detail();
  }

  public void deleteRun(UUID runId) {
    StoredRun stored = runs.get(runId);
    if (stored == null) {
      return;
    }
    RunState state = stored.detail().getState();
    if (state == RunState.QUEUED || state == RunState.PREPARING || state == RunState.RUNNING) {
      throw problem(HttpStatus.CONFLICT, "진행 중인 실험은 삭제할 수 없습니다.");
    }
    runs.remove(runId);
  }

  public KillSwitch getKillSwitch() {
    return killSwitch.get();
  }

  public KillSwitch engageKillSwitch() {
    KillSwitch next = new KillSwitch(true).engagedAt(OffsetDateTime.now()).engagedBy("admin");
    killSwitch.set(next);
    for (StoredRun stored : runs.values()) {
      RunState state = stored.detail().getState();
      if (state == RunState.QUEUED || state == RunState.PREPARING || state == RunState.RUNNING) {
        stored.abortRequested().set(true);
        if (state == RunState.QUEUED) {
          queue.remove(stored.detail().getRunId());
          transitionTerminal(
              stored,
              RunState.ABORTED,
              endReason(EndReason.CodeEnum.KILL_SWITCH, "킬 스위치로 실험이 중단되었습니다."));
        } else if (state == RunState.RUNNING) {
          stopLoadRunner(stored.detail().getRunId());
        }
      }
    }
    return next;
  }

  public KillSwitch releaseKillSwitch() {
    KillSwitch next = new KillSwitch(false);
    killSwitch.set(next);
    return next;
  }

  public void acceptLoadRunnerMetrics(UUID runId, MetricSample sample) {
    StoredRun stored = runs.get(runId);
    if (stored == null) {
      return;
    }
    sample.setRunId(runId);
    stored.samples().add(sample);
    sseHub.publishMetrics(runId, sample);
  }

  public void markLoadRunnerComplete(UUID runId) {
    StoredRun stored = runs.get(runId);
    if (stored != null) {
      stored.loadFinished().set(true);
    }
  }

  public RunStateEvent currentStateEvent(UUID runId) {
    StoredRun stored = runs.get(runId);
    if (stored == null) {
      throw problem(HttpStatus.NOT_FOUND, "실험을 찾을 수 없습니다: " + runId);
    }
    RunDetail d = stored.detail();
    return new RunStateEvent(d.getRunId(), d.getState(), OffsetDateTime.now())
        .queuePosition(d.getQueuePosition())
        .endReason(d.getEndReason());
  }

  public boolean isTerminal(UUID runId) {
    StoredRun stored = runs.get(runId);
    if (stored == null) {
      return true;
    }
    RunState s = stored.detail().getState();
    return s == RunState.COMPLETED
        || s == RunState.CANCELLED
        || s == RunState.ABORTED
        || s == RunState.FAILED;
  }

  private void processQueue() {
    while (true) {
      try {
        UUID runId = queue.take();
        StoredRun stored = runs.get(runId);
        if (stored == null || isTerminal(runId)) {
          continue;
        }
        executeSingleRun(stored);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      } catch (Exception ignored) {
      }
    }
  }

  private void executeSingleRun(StoredRun stored) {
    RunDetail detail = stored.detail();
    UUID runId = detail.getRunId();
    String targetUrl = scenarioRegistry.resolveServiceBaseUrl(detail.getScenarioId()).orElse(null);
    if (targetUrl == null) {
      transitionTerminal(
          stored,
          RunState.FAILED,
          endReason(EndReason.CodeEnum.TARGET_UNAVAILABLE, "대상 서비스 주소를 찾을 수 없습니다."));
      return;
    }

    try {
      transitionState(stored, RunState.PREPARING);
      detail.setStartedAt(OffsetDateTime.now());
      restClient
          .post()
          .uri(targetUrl + "/internal/scenario/runs/" + runId + "/prepare")
          .body(detail.getSettings())
          .retrieve()
          .toBodilessEntity();
      awaitTask(targetUrl + "/internal/scenario/runs/" + runId + "/prepare", stored);
      if (checkInterrupted(stored)) {
        return;
      }

      transitionState(stored, RunState.RUNNING);
      startLoadRunner(detail);

      while (!stored.loadFinished().get() && !checkInterrupted(stored)) {
        Thread.sleep(1000L);
        try {
          RunStatus status =
              restClient
                  .get()
                  .uri(targetUrl + "/internal/scenario/runs/" + runId + "/status")
                  .retrieve()
                  .body(RunStatus.class);
          if (status != null && Boolean.TRUE.equals(status.getEndConditionMet())) {
            stopLoadRunner(runId);
            break;
          }
        } catch (Exception ignored) {
        }
      }

      if (checkInterrupted(stored)) {
        stopLoadRunner(runId);
        return;
      }

      if (Boolean.TRUE.equals(stored.scenario().getManifest().getPostprocess().getSupported())) {
        restClient
            .post()
            .uri(targetUrl + "/internal/scenario/runs/" + runId + "/postprocess")
            .retrieve()
            .toBodilessEntity();
        awaitTask(targetUrl + "/internal/scenario/runs/" + runId + "/postprocess", stored);
      }

      transitionState(stored, RunState.VERIFYING);
      restClient
          .post()
          .uri(targetUrl + "/internal/scenario/runs/" + runId + "/verify")
          .retrieve()
          .toBodilessEntity();
      VerifyStatus verifyStatus =
          awaitVerify(targetUrl + "/internal/scenario/runs/" + runId + "/verify");
      if (verifyStatus != null && verifyStatus.getResult() != null) {
        detail.setVerification(verifyStatus.getResult());
      }

      detail.setSummary(computeSummary(stored.samples()));
      transitionTerminal(
          stored,
          RunState.COMPLETED,
          endReason(EndReason.CodeEnum.COMPLETED, "부하 실행 및 정합성 검증이 완료되었습니다."));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      transitionTerminal(
          stored, RunState.ABORTED, endReason(EndReason.CodeEnum.LOAD_ERROR, "실행 스레드가 중단되었습니다."));
    } catch (Exception e) {
      transitionTerminal(
          stored,
          RunState.FAILED,
          endReason(EndReason.CodeEnum.LOAD_ERROR, "실행 중 오류: " + e.getMessage()));
    } finally {
      try {
        restClient
            .post()
            .uri(targetUrl + "/internal/scenario/runs/" + runId + "/reset")
            .retrieve()
            .toBodilessEntity();
      } catch (Exception ignored) {
      }
    }
  }

  private void startLoadRunner(RunDetail detail) {
    var load = detail.getSettings().getLoad();
    Map<String, Object> body =
        Map.ofEntries(
            Map.entry("runId", detail.getRunId()),
            Map.entry("scenarioId", detail.getScenarioId()),
            Map.entry("axisId", detail.getStrategy().getAxisId()),
            Map.entry("strategyId", detail.getStrategy().getStrategyId()),
            Map.entry("mode", load.getMode().getValue()),
            Map.entry("shape", load.getShape().getValue()),
            Map.entry(
                "requestsPerSecond",
                load.getRequestsPerSecond() == null ? 50 : load.getRequestsPerSecond()),
            Map.entry("virtualUsers", load.getVirtualUsers()),
            Map.entry("rampSeconds", load.getRampSeconds()),
            Map.entry("holdSeconds", load.getHoldSeconds()),
            Map.entry(
                "thinkTimeMillis",
                load.getThinkTimeMillis() == null ? 0L : load.getThinkTimeMillis()),
            Map.entry("settings", detail.getSettings().getSettings()));

    restClient
        .post()
        .uri(loadRunnerBaseUrl + "/control/runs/" + detail.getRunId() + "/start")
        .body(body)
        .retrieve()
        .toBodilessEntity();
  }

  private void stopLoadRunner(UUID runId) {
    try {
      restClient
          .post()
          .uri(loadRunnerBaseUrl + "/control/runs/" + runId + "/stop")
          .retrieve()
          .toBodilessEntity();
    } catch (Exception ignored) {
    }
  }

  private void awaitTask(String url, StoredRun stored) throws InterruptedException {
    long deadline = System.currentTimeMillis() + 120_000L;
    while (System.currentTimeMillis() < deadline && !checkInterrupted(stored)) {
      TaskStatus status = restClient.get().uri(url).retrieve().body(TaskStatus.class);
      if (status != null) {
        if (status.getState() == TaskState.SUCCEEDED) {
          return;
        }
        if (status.getState() == TaskState.FAILED) {
          throw new IllegalStateException(
              status.getMessage() == null ? "작업 실패" : status.getMessage());
        }
      }
      Thread.sleep(500L);
    }
    throw new IllegalStateException("작업 대기 시간 초과: " + url);
  }

  private VerifyStatus awaitVerify(String url) throws InterruptedException {
    long deadline = System.currentTimeMillis() + 60_000L;
    while (System.currentTimeMillis() < deadline) {
      VerifyStatus status = restClient.get().uri(url).retrieve().body(VerifyStatus.class);
      if (status != null && status.getState() != TaskState.RUNNING) {
        return status;
      }
      Thread.sleep(500L);
    }
    return null;
  }

  private boolean checkInterrupted(StoredRun stored) {
    if (stored.abortRequested().get()) {
      transitionTerminal(
          stored,
          RunState.ABORTED,
          endReason(EndReason.CodeEnum.KILL_SWITCH, "킬 스위치로 실험이 중단되었습니다."));
      return true;
    }
    if (stored.cancelRequested().get()) {
      transitionTerminal(
          stored,
          RunState.CANCELLED,
          endReason(EndReason.CodeEnum.CANCELLED_BY_USER, "사용자가 실험을 취소했습니다."));
      return true;
    }
    return false;
  }

  private void transitionState(StoredRun stored, RunState nextState) {
    RunDetail detail = stored.detail();
    detail.setState(nextState);
    detail.setQueuePosition(null);
    sseHub.publishState(
        detail.getRunId(), new RunStateEvent(detail.getRunId(), nextState, OffsetDateTime.now()));
  }

  private void transitionTerminal(StoredRun stored, RunState terminal, EndReason reason) {
    RunDetail detail = stored.detail();
    detail.setState(terminal);
    detail.setQueuePosition(null);
    detail.setEndReason(reason);
    detail.setFinishedAt(OffsetDateTime.now());
    sseHub.publishEnd(
        detail.getRunId(),
        new RunStateEvent(detail.getRunId(), terminal, OffsetDateTime.now()).endReason(reason));
  }

  private static SummaryMetrics computeSummary(List<MetricSample> samples) {
    List<MetricSample> effective =
        samples.stream().filter(s -> s.getPhase() != Phase.WARMUP).toList();
    if (effective.isEmpty()) {
      return new SummaryMetrics()
          .avgTps(0.0)
          .maxTps(0.0)
          .avgSuccessTps(0.0)
          .latencyMillis(new LatencyPercentiles().p50(0.0).p95(0.0).p99(0.0))
          .errorRate(0.0)
          .rejectionRate(0.0)
          .contentionRate(0.0);
    }
    double avgTps = effective.stream().mapToDouble(MetricSample::getTps).average().orElse(0.0);
    double maxTps = effective.stream().mapToDouble(MetricSample::getTps).max().orElse(0.0);
    double avgSuccess =
        effective.stream().mapToDouble(MetricSample::getSuccessTps).average().orElse(0.0);
    double p50 =
        effective.stream().mapToDouble(s -> s.getLatencyMillis().getP50()).average().orElse(0.0);
    double p95 =
        effective.stream().mapToDouble(s -> s.getLatencyMillis().getP95()).average().orElse(0.0);
    double p99 =
        effective.stream().mapToDouble(s -> s.getLatencyMillis().getP99()).max().orElse(0.0);
    double errorRate =
        effective.stream().mapToDouble(MetricSample::getErrorRate).average().orElse(0.0);
    double rejectionRate =
        effective.stream().mapToDouble(MetricSample::getRejectionRate).average().orElse(0.0);
    double contentionRate =
        effective.stream().mapToDouble(MetricSample::getContentionRate).average().orElse(0.0);
    return new SummaryMetrics()
        .avgTps(avgTps)
        .maxTps(maxTps)
        .avgSuccessTps(avgSuccess)
        .latencyMillis(new LatencyPercentiles().p50(p50).p95(p95).p99(p99))
        .errorRate(errorRate)
        .rejectionRate(rejectionRate)
        .contentionRate(contentionRate);
  }

  private static EndReason endReason(EndReason.CodeEnum code, String message) {
    return new EndReason(code).message(message);
  }

  private static RunSummary toSummary(RunDetail d) {
    return new RunSummary(
            d.getRunId(),
            d.getBatchId(),
            d.getScenarioId(),
            d.getStrategy(),
            d.getState(),
            d.getRequestedBy(),
            d.getCreatedAt())
        .batchIndex(d.getBatchIndex())
        .queuePosition(d.getQueuePosition())
        .startedAt(d.getStartedAt())
        .finishedAt(d.getFinishedAt())
        .summary(d.getSummary());
  }

  private static ErrorResponseException problem(HttpStatus status, String detail) {
    return new ErrorResponseException(
        status, ProblemDetail.forStatusAndDetail(status, detail), null);
  }

  private record StoredRun(
      RunDetail detail,
      ScenarioDetail scenario,
      List<MetricSample> samples,
      AtomicBoolean cancelRequested,
      AtomicBoolean abortRequested,
      AtomicBoolean loadFinished) {
    StoredRun(RunDetail detail, ScenarioDetail scenario) {
      this(
          detail,
          scenario,
          new CopyOnWriteArrayList<>(),
          new AtomicBoolean(false),
          new AtomicBoolean(false),
          new AtomicBoolean(false));
    }
  }
}
