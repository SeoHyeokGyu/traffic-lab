package lab.traffic.experiment;

import static lab.traffic.experiment.Problems.problem;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicReference;
import lab.traffic.contract.model.CreateRunsRequest;
import lab.traffic.contract.model.EndReason;
import lab.traffic.contract.model.KillSwitch;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.RunBatch;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunPage;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.RunStateEvent;
import lab.traffic.contract.model.RunSummary;
import lab.traffic.contract.model.ScenarioDetail;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/** 실험 대기열 · 실행 API · 킬 스위치 · load-runner 콜백을 받는 진입점. 실험 하나의 진행은 RunExecutor 가 한다. */
@Slf4j
@Component
public class ExperimentOrchestrator {

  private final ScenarioRegistryService scenarioRegistry;
  private final RunSseHub sseHub;
  private final RunStore store;
  private final RunTracker tracker;
  private final RunExecutor executor;
  private final RunRequestValidator validator;
  private final LoadRunnerClient loadRunner;
  private final ExperimentProperties properties;
  private final List<RunDetail> abandoned;
  private Thread worker;

  private static final Duration WORKER_STOP_TIMEOUT = Duration.ofSeconds(10);

  private static final int RUNS_PER_PAGE = 20;

  /** 등록 시각이 같아도 페이지를 넘길 때 순서가 바뀌지 않게 나머지로 고정한다. */
  private static final Comparator<RunSummary> NEWEST_FIRST =
      Comparator.comparing((RunSummary run) -> run.getCreatedAt().toInstant())
          .thenComparing(
              RunSummary::getBatchIndex, Comparator.nullsFirst(Comparator.naturalOrder()))
          .thenComparing(RunSummary::getRunId)
          .reversed();

  private final BlockingQueue<UUID> queue = new LinkedBlockingQueue<>();
  private final AtomicReference<KillSwitch> killSwitch =
      new AtomicReference<>(new KillSwitch(false));

  public ExperimentOrchestrator(
      ScenarioRegistryService scenarioRegistry,
      RunSseHub sseHub,
      RunStore store,
      ExperimentProperties properties,
      RestClient experimentRestClient) {
    this.scenarioRegistry = scenarioRegistry;
    this.sseHub = sseHub;
    this.store = store;
    this.tracker = new RunTracker(sseHub, store);
    this.properties = properties;
    this.loadRunner = new LoadRunnerClient(experimentRestClient, properties.loadRunnerUrl());
    ScenarioClient scenarioClient = new ScenarioClient(experimentRestClient);
    this.executor =
        new RunExecutor(
            tracker,
            scenarioRegistry,
            scenarioClient,
            loadRunner,
            new PrometheusMetricsClient(experimentRestClient, properties.prometheusUrl()),
            properties);
    this.validator = new RunRequestValidator(scenarioRegistry, scenarioClient);
    this.abandoned = restorePersistedRuns();
  }

  /**
   * 대기열 작업 스레드를 띄운다. 먼저 다시 뜨기 전에 끝나지 않은 실험을 정리하므로 Eureka 클라이언트가 등록 · 조회를 시작한 뒤(애플리케이션 준비 뒤)에 한다.
   */
  @EventListener(ApplicationReadyEvent.class)
  public synchronized void start() {
    if (worker == null) {
      worker = Thread.ofVirtual().name("experiment-worker").start(this::processQueue);
    }
  }

  /** 작업 스레드를 멈춘다. 진행 중인 실험은 부하 중지 · 장애 해제만 하고 그대로 남긴다. 다음 기동이 FAILED 로 끝내고 reset 한다. */
  @PreDestroy
  public synchronized void stop() {
    if (worker == null) {
      return;
    }
    worker.interrupt();
    try {
      worker.join(WORKER_STOP_TIMEOUT);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    worker = null;
  }

  public RunBatch createRuns(CreateRunsRequest request) {
    rejectIfKillSwitchEngaged();
    ScenarioDetail scenario =
        Optional.ofNullable(request.getScenarioId())
            .flatMap(scenarioRegistry::getScenario)
            .orElseThrow(() ->
                problem(HttpStatus.BAD_REQUEST, "실행 가능한 시나리오가 아닙니다: " + request.getScenarioId()));

    validator.validate(request, scenario.getManifest());
    // 대상 서비스의 validate 를 기다리는 동안(최대 HTTP 제한 시간) 켜졌을 수 있다.
    rejectIfKillSwitchEngaged();

    UUID batchId = UUID.randomUUID();
    int repeat = request.getRepeat() == null ? 1 : request.getRepeat();
    List<RunSummary> summaries = new ArrayList<>(repeat);

    for (int i = 0; i < repeat; i++) {
      RunSettings settings = request.getRun();
      RunDetail detail =
          new RunDetail(
                  UUID.randomUUID(),
                  batchId,
                  request.getScenarioId(),
                  settings.getStrategy(),
                  RunState.QUEUED,
                  "operator",
                  OffsetDateTime.now(),
                  settings,
                  scenario.getManifest().getVersion())
              .batchIndex(i)
              .queuePosition(queue.size() + 1)
              .faults(request.getFaults() == null ? List.of() : request.getFaults());
      tracker.add(new StoredRun(detail, scenario));
      queue.offer(detail.getRunId());
      summaries.add(toSummary(detail));
    }
    return new RunBatch(batchId, summaries);
  }

  private void rejectIfKillSwitchEngaged() {
    if (Boolean.TRUE.equals(killSwitch.get().getEngaged())) {
      throw problem(HttpStatus.CONFLICT, "킬 스위치가 켜져 있어 새 실험을 등록할 수 없습니다.");
    }
  }

  /** 조건에 맞는 실험을 최신순으로 한 페이지 돌려준다. total 은 조건에 맞는 전체 수다. 음수 페이지는 첫 페이지로 본다. */
  RunPage listRuns(RunFilter filter, int page) {
    // 실행 중에도 상태가 바뀌므로 먼저 복사한다. 거른 상태와 돌려주는 상태가 같아야 한다.
    List<RunSummary> matching =
        tracker.all().stream()
            .map(stored -> toSummary(stored.detail()))
            .filter(filter::matches)
            .sorted(NEWEST_FIRST)
            .toList();
    int number = Math.max(0, page);
    List<RunSummary> items =
        matching.stream().skip((long) number * RUNS_PER_PAGE).limit(RUNS_PER_PAGE).toList();
    return new RunPage(items, number, RUNS_PER_PAGE, matching.size());
  }

  public Optional<RunDetail> getRun(UUID runId) {
    return tracker.find(runId).map(StoredRun::detail);
  }

  public List<MetricSample> getRunMetrics(UUID runId) {
    return require(runId).samples();
  }

  /**
   * QUEUED 는 바로 CANCELLED. PREPARING · RUNNING 은 실행 스레드가 정리한 뒤 CANCELLED 로 끝낸다. 상태 확인과 취소 신호는 실험 잠금
   * 안에서 한다. 실행 스레드도 같은 잠금 안에서 VERIFYING 으로 들어가므로 VERIFYING 에 들어간 뒤의 취소는 409 다.
   */
  public RunDetail cancelRun(UUID runId) {
    StoredRun stored = require(runId);
    RunState state;
    synchronized (stored) {
      state = stored.detail().getState();
      if (state != RunState.QUEUED && state != RunState.PREPARING && state != RunState.RUNNING) {
        throw problem(HttpStatus.CONFLICT, "취소할 수 없는 상태입니다: " + state);
      }
      stored.requestCancel();
    }
    if (state == RunState.QUEUED) {
      queue.remove(runId);
      tracker.finishIf(
          stored,
          RunState.QUEUED,
          RunState.CANCELLED,
          new EndReason(EndReason.CodeEnum.CANCELLED_BY_USER).message("사용자가 대기 중인 실험을 취소했습니다."));
    } else if (state == RunState.RUNNING) {
      stopLoadRunner(runId);
    }
    return stored.detail();
  }

  public void deleteRun(UUID runId) {
    Optional<StoredRun> stored = tracker.find(runId);
    if (stored.isEmpty()) {
      return;
    }
    if (!stored.get().isTerminal()) {
      throw problem(HttpStatus.CONFLICT, "진행 중인 실험은 삭제할 수 없습니다.");
    }
    tracker.remove(runId);
  }

  public KillSwitch getKillSwitch() {
    return killSwitch.get();
  }

  /** 끝나지 않은 모든 실험(대기 · 준비 · 실행 · 검증)을 ABORTED 로 끝낸다(기능 명세 §4.9). 부하는 바로 멈춘다. */
  public KillSwitch engageKillSwitch() {
    KillSwitch next = new KillSwitch(true).engagedAt(OffsetDateTime.now()).engagedBy("admin");
    killSwitch.set(next);
    EndReason reason = killSwitchReason();
    for (StoredRun stored : tracker.all()) {
      RunState state = stored.detail().getState();
      if (RunTracker.isTerminal(state)) {
        continue;
      }
      stored.requestAbort();
      if (state == RunState.QUEUED) {
        queue.remove(stored.detail().getRunId());
        tracker.finishIf(stored, RunState.QUEUED, RunState.ABORTED, reason);
      } else if (state == RunState.RUNNING) {
        stopLoadRunner(stored.detail().getRunId());
      }
    }
    return next;
  }

  public KillSwitch releaseKillSwitch() {
    KillSwitch next = new KillSwitch(false);
    killSwitch.set(next);
    return next;
  }

  /** load-runner 는 장애 적용 시각을 모르므로 faultActive 를 장애 주입 모듈이 실제로 적용 · 해제한 시각으로 덮어쓴다. */
  public void acceptLoadRunnerMetrics(UUID runId, MetricSample sample) {
    tracker
        .find(runId)
        .ifPresent(stored -> {
          sample.setRunId(runId);
          sample.setFaultActive(stored.faultActiveAt(sample.getSecond()));
          ServerMetrics serverMetrics = stored.serverMetrics();
          if (serverMetrics != null) {
            serverMetrics.attachTo(sample);
          }
          stored.addSample(sample);
          sseHub.publishMetrics(runId, sample);
        });
  }

  public void markLoadRunnerComplete(UUID runId) {
    tracker.find(runId).ifPresent(StoredRun::markLoadFinished);
  }

  public RunStateEvent currentStateEvent(UUID runId) {
    RunDetail d = require(runId).detail();
    return new RunStateEvent(d.getRunId(), d.getState(), OffsetDateTime.now())
        .queuePosition(d.getQueuePosition())
        .endReason(d.getEndReason());
  }

  public boolean isTerminal(UUID runId) {
    return tracker.find(runId).map(StoredRun::isTerminal).orElse(true);
  }

  private void processQueue() {
    try {
      long deadline = RunExecutor.deadlineAfter(properties.abandonedCleanupTimeout());
      for (RunDetail detail : abandoned) {
        executor.cleanUpAbandoned(detail, deadline);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return;
    }
    while (true) {
      try {
        UUID runId = queue.take();
        Optional<StoredRun> stored = tracker.find(runId);
        if (stored.isEmpty() || stored.get().isTerminal()) {
          continue;
        }
        // 등록 때 킬 스위치를 봤어도 그 뒤에 켜졌을 수 있다.
        if (Boolean.TRUE.equals(killSwitch.get().getEngaged())) {
          stored.get().requestAbort();
          tracker.finish(stored.get(), RunState.ABORTED, killSwitchReason());
          continue;
        }
        executor.execute(stored.get());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      } catch (Throwable e) {
        // 작업 스레드가 죽으면 대기열이 멈춘다. Error 도 기록하고 다음 실험으로 간다.
        log.error("experiment worker failed", e);
      }
    }
  }

  /**
   * platform-db 의 실험을 올린다. 서비스가 다시 뜨면 진행 중이던 실험을 이어갈 수 없으므로 FAILED 로 끝낸다. 이미 시작했던 실험은 돌려주어 작업 스레드가
   * 부하 · 장애 · 대상 데이터를 정리하게 한다.
   */
  private List<RunDetail> restorePersistedRuns() {
    List<RunDetail> persisted;
    try {
      persisted = store.findAll();
    } catch (RuntimeException e) {
      log.error("loading runs from platform-db failed; starting with no history", e);
      return List.of();
    }
    EndReason reason =
        new EndReason(EndReason.CodeEnum.LOAD_ERROR)
            .message("experiment-service 가 다시 시작돼 실험을 이어갈 수 없습니다.");
    List<RunDetail> started = new ArrayList<>();
    for (RunDetail detail : persisted) {
      StoredRun stored = new StoredRun(detail, null);
      tracker.restore(stored);
      RunState state = detail.getState();
      if (RunTracker.isTerminal(state)) {
        continue;
      }
      tracker.finish(stored, RunState.FAILED, reason);
      if (state != RunState.QUEUED) {
        started.add(detail);
      }
    }
    return started;
  }

  private static EndReason killSwitchReason() {
    return new EndReason(EndReason.CodeEnum.KILL_SWITCH).message("킬 스위치로 실험이 중단되었습니다.");
  }

  private void stopLoadRunner(UUID runId) {
    try {
      loadRunner.stop(runId);
    } catch (RestClientException e) {
      log.warn("run {}: load-runner stop failed: {}", runId, e.getMessage());
    }
  }

  StoredRun require(UUID runId) {
    return tracker
        .find(runId)
        .orElseThrow(() -> problem(HttpStatus.NOT_FOUND, "실험을 찾을 수 없습니다: " + runId));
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
}
