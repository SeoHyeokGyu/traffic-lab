package lab.traffic.experiment;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;
import lab.traffic.contract.model.EndReason;
import lab.traffic.contract.model.EndReason.CodeEnum;
import lab.traffic.contract.model.FaultCondition;
import lab.traffic.contract.model.FaultKind;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.RunStatus;
import lab.traffic.contract.model.ScenarioDetail;
import lab.traffic.contract.model.SettingDefinition;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.TaskStatus;
import lab.traffic.contract.model.VerifyStatus;
import lab.traffic.experiment.ScenarioClient.Task;
import lab.traffic.experiment.ServerMetrics.SettledMetrics;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

/**
 * 실험 하나를 PREPARING → RUNNING → VERIFYING → 종료까지 진행한다(기능 명세 §4.2, scenario-contract.md §2).
 *
 * <p>어느 단계에서 끝나든 부하 중지 · 장애 해제 · 지표 요약을 한 뒤 종료 상태로 옮기고, 그다음 reset 이 끝나기를(제한 시간까지) 기다린다. 대기열 작업 스레드는
 * 이 메서드가 돌아온 뒤에 다음 실험을 꺼내므로 다음 prepare 는 앞 실험의 reset 뒤에 온다.
 *
 * <p>서비스가 종료될 때는 부하 중지 · 장애 해제만 하고 진행 중 상태로 남긴다. 다시 뜰 때 강제 종료된 실험과 같은 경로({@link
 * #cleanUpAbandoned})가 FAILED 로 끝내고 reset 한다.
 */
@Slf4j
final class RunExecutor {

  private static final Duration MAX_START_BACKOFF = Duration.ofSeconds(2);

  private final RunTracker tracker;
  private final ScenarioRegistryService scenarioRegistry;
  private final ScenarioClient scenarioClient;
  private final LoadRunnerClient loadRunner;
  private final PrometheusMetricsClient prometheus;
  private final ExperimentProperties properties;

  RunExecutor(
      RunTracker tracker,
      ScenarioRegistryService scenarioRegistry,
      ScenarioClient scenarioClient,
      LoadRunnerClient loadRunner,
      PrometheusMetricsClient prometheus,
      ExperimentProperties properties) {
    this.tracker = tracker;
    this.scenarioRegistry = scenarioRegistry;
    this.scenarioClient = scenarioClient;
    this.loadRunner = loadRunner;
    this.prometheus = prometheus;
    this.properties = properties;
  }

  void execute(StoredRun run) throws InterruptedException {
    RunDetail detail = run.detail();
    String targetUrl = scenarioRegistry.resolveServiceBaseUrl(detail.getScenarioId()).orElse(null);
    if (targetUrl == null) {
      tracker.finish(
          run,
          RunState.FAILED,
          new EndReason(CodeEnum.TARGET_UNAVAILABLE).message("대상 서비스 주소를 찾을 수 없습니다."));
      return;
    }
    if (!tracker.advance(run, RunState.PREPARING)) {
      return;
    }
    // 저장 중에 종료 인터럽트가 닿으면 DB 에는 QUEUED 로 남고 다음 기동은 QUEUED 를 정리하지 않는다. prepare 를 보내지 않고 멈춘다.
    if (Thread.interrupted()) {
      throw new InterruptedException();
    }
    new Execution(run, targetUrl).run();
  }

  /**
   * 서비스가 다시 뜰 때 끝나지 않은 채 남은 실험의 부하 · 장애 · 데이터를 정리한다. 막 뜬 뒤라 대상이 Eureka 에 아직 안 보일 수 있어 deadline 까지
   * 다시 찾는다. 실패는 기록만 한다.
   */
  void cleanUpAbandoned(RunDetail detail, long deadline) throws InterruptedException {
    UUID runId = detail.getRunId();
    ignoreFailure("load-runner stop", runId, () -> loadRunner.stop(runId));
    Optional<String> targetUrl = awaitTarget(detail.getScenarioId(), deadline);
    if (targetUrl.isEmpty()) {
      log.warn("run {}: target for {} not found, skipping cleanup", runId, detail.getScenarioId());
      return;
    }
    ignoreFailure("DELETE faults", runId, () -> scenarioClient.clearFaults(targetUrl.get(), runId));
    reset(targetUrl.get(), runId);
  }

  private Optional<String> awaitTarget(String scenarioId, long deadline)
      throws InterruptedException {
    while (true) {
      Optional<String> url = scenarioRegistry.resolveServiceBaseUrl(scenarioId);
      if (url.isPresent() || System.nanoTime() >= deadline) {
        return url;
      }
      Thread.sleep(properties.pollInterval());
    }
  }

  private void reset(String targetUrl, UUID runId) throws InterruptedException {
    try {
      long deadline = deadlineAfter(properties.resetTimeout());
      startTask(targetUrl, runId, Task.RESET, null, deadline, () -> {});
      Optional<TaskStatus> status =
          poll(
              () -> scenarioClient.taskStatus(targetUrl, runId, Task.RESET, TaskStatus.class),
              s -> s.getState() != TaskState.RUNNING,
              deadline,
              () -> {});
      if (status.isEmpty()) {
        log.warn("run {}: reset did not finish within {}", runId, properties.resetTimeout());
      } else if (status.get().getState() == TaskState.FAILED) {
        log.warn("run {}: reset failed: {}", runId, status.get().getMessage());
      }
    } catch (RestClientException e) {
      // 계약 §2: 실패하면 기록만 하고 다음 prepare 가 한 번 더 지운다.
      log.warn("run {}: reset request failed: {}", runId, e.getMessage());
    }
  }

  /**
   * 작업 시작 POST 를 보낸다. 계약 §2 는 POST 도 다시 보내도 안전하다고 하므로 네트워크 오류 · 5xx 는 deadline 까지 간격을 늘리며 다시 보낸다.
   * 4xx 는 다시 보내도 같으므로 바로 던진다.
   */
  private void startTask(
      String targetUrl, UUID runId, Task task, Object body, long deadline, Runnable checkpoint)
      throws InterruptedException {
    long backoffMillis = Math.max(1, properties.pollInterval().toMillis());
    while (true) {
      checkpoint.run();
      try {
        scenarioClient.start(targetUrl, runId, task, body);
        return;
      } catch (ResourceAccessException | HttpServerErrorException e) {
        if (System.nanoTime() >= deadline) {
          throw e;
        }
        log.debug("run {}: POST {} failed, retrying: {}", runId, task, e.getMessage());
      }
      Thread.sleep(backoffMillis);
      backoffMillis = Math.min(backoffMillis * 2, MAX_START_BACKOFF.toMillis());
    }
  }

  static long deadlineAfter(Duration timeout) {
    return System.nanoTime() + timeout.toNanos();
  }

  /**
   * fetch 결과가 done 을 만족할 때까지 pollInterval 마다 다시 부른다. deadline 을 넘으면 빈 값. 네트워크 오류는 다시 시도한다(계약 §2 "다시
   * 보내도 안전하다").
   */
  private <T> Optional<T> poll(
      Supplier<T> fetch, Predicate<T> done, long deadline, Runnable checkpoint)
      throws InterruptedException {
    while (true) {
      checkpoint.run();
      try {
        T value = fetch.get();
        if (value != null && done.test(value)) {
          return Optional.of(value);
        }
      } catch (RestClientException e) {
        log.debug("poll failed, retrying: {}", e.getMessage());
      }
      if (System.nanoTime() >= deadline) {
        return Optional.empty();
      }
      Thread.sleep(properties.pollInterval());
    }
  }

  private static void ignoreFailure(String action, UUID runId, Runnable call) {
    try {
      call.run();
    } catch (RestClientException e) {
      log.warn("run {}: {} failed: {}", runId, action, e.getMessage());
    } catch (RuntimeException e) {
      log.warn("run {}: {} failed", runId, action, e);
    }
  }

  /** 실험 하나의 실행 상태(부하 시작 여부, 장애 적용 여부). */
  private final class Execution {

    private final StoredRun run;
    private final RunDetail detail;
    private final UUID runId;
    private final String targetUrl;
    private final FaultCondition fault;
    private boolean loadStarted;
    private long loadStartNanos;
    private long loadEndNanos;
    private boolean faultApplied;
    private boolean faultCleared;
    private boolean verifying;

    Execution(StoredRun run, String targetUrl) {
      this.run = run;
      this.detail = run.detail();
      this.runId = detail.getRunId();
      this.targetUrl = targetUrl;
      List<FaultCondition> faults = detail.getFaults();
      this.fault = faults == null || faults.isEmpty() ? null : faults.getFirst();
    }

    /**
     * 어떤 예외(Error 포함)로 빠져나가도 종료 상태로 옮긴다. 종료 상태가 없으면 실험이 진행 중으로 남아 {@code end} 이벤트 · 삭제 · 킬 스위치가 모두
     * 막힌다. 서비스 종료(인터럽트)만 예외다. 끝까지 가지 못한 실험은 진행 중으로 남겨 다음 기동이 정리하게 한다.
     */
    void run() throws InterruptedException {
      RunEnded outcome = RunEnded.failed(failureCode(detail.getState()), "실행이 예기치 않게 중단되었습니다.");
      boolean interrupted = false;
      try {
        prepare();
        runLoad();
        postprocess();
        verify();
        outcome = new RunEnded(RunState.COMPLETED, CodeEnum.COMPLETED, "부하 실행 및 정합성 검증이 완료되었습니다.");
      } catch (RunEnded ended) {
        outcome = ended;
      } catch (InterruptedException e) {
        interrupted = true;
        throw e;
      } catch (Exception e) {
        // HTTP 호출 중에 닿은 종료 인터럽트는 InterruptedException 이 아니라 RestClientException 으로 나오고 표시만 남는다.
        if (!Thread.currentThread().isInterrupted()) {
          log.warn("run {}: failed in {}", runId, detail.getState(), e);
        }
        outcome = RunEnded.failed(failureCode(detail.getState()), "실행 중 오류: " + e.getMessage());
      } finally {
        // 인터럽트 표시가 남아 있으면 stop · DELETE faults 가 보내지지도 않고 실패하고 종료 상태 저장도 실패할 수 있다. 정리 앞뒤로 지우고
        // 끝에서 되살린다.
        interrupted |= Thread.interrupted();
        try {
          cleanUp(interrupted);
        } finally {
          interrupted |= Thread.interrupted();
          // 종료 중의 FAILED 는 인터럽트가 만든 것일 수 있다(장애 적용 실패 등으로 보인다). 저장하면 다음 기동이 reset 을 보내지 않아 대상이 이후
          // prepare 를 모두 409 로 거절하므로 진행 중으로 남긴다. 완료 · 취소 · 중단은 이미 정해진 결과라 저장한다.
          if (!interrupted || outcome.state() != RunState.FAILED) {
            tracker.finish(run, outcome.state(), outcome.reason());
          } else {
            log.info(
                "run {}: shut down in {}, leaving it for the next start", runId, detail.getState());
          }
          if (interrupted) {
            Thread.currentThread().interrupt();
          } else {
            reset(targetUrl, runId);
          }
        }
      }
    }

    private void prepare() throws InterruptedException {
      detail.setStartedAt(java.time.OffsetDateTime.now());
      long deadline = deadlineAfter(properties.prepareTimeout());
      startPhase(Task.PREPARE, detail.getSettings(), deadline, CodeEnum.PREPARE_FAILED);
      TaskStatus status =
          poll(
                  () -> scenarioClient.taskStatus(targetUrl, runId, Task.PREPARE, TaskStatus.class),
                  s -> s.getState() != TaskState.RUNNING,
                  deadline,
                  this::checkpoint)
              .orElseThrow(() ->
                  RunEnded.failed(
                      CodeEnum.PREPARE_FAILED,
                      "데이터 준비가 제한 시간(" + properties.prepareTimeout() + ") 안에 끝나지 않았습니다."));
      if (status.getState() == TaskState.FAILED) {
        throw RunEnded.failed(CodeEnum.PREPARE_FAILED, "데이터 준비 실패: " + status.getMessage());
      }
      checkpoint();
      checkFaultSupported();
      if (fault != null && fault.getStartAtSecond() == 0) {
        applyFault(0);
      }
    }

    private void runLoad() throws InterruptedException {
      tracker.advance(run, RunState.RUNNING);
      checkpoint();
      ignoreFailure("reading server metrics", runId, this::startServerMetrics);
      try {
        runLoadUntilEnd();
      } finally {
        loadEndNanos = System.nanoTime();
        if (run.serverMetrics() != null) {
          run.serverMetrics().stop();
        }
      }
    }

    private void startServerMetrics() {
      ServerMetrics metrics =
          new ServerMetrics(prometheus, detail, run.scenario(), properties, System::nanoTime);
      run.serverMetrics(metrics);
      metrics.start();
    }

    private void runLoadUntilEnd() throws InterruptedException {
      // 응답을 못 받아도(읽기 제한 시간 초과) load-runner 는 부하를 시작했을 수 있다. 정리가 stop 을 꼭 보내도록 먼저 표시한다(stop
      // 은 몇 번 보내도 안전하다).
      loadStarted = true;
      loadStartNanos = System.nanoTime();
      loadRunner.start(detail);
      long deadline = loadStartNanos + loadDuration().plus(properties.runningGrace()).toNanos();
      while (!run.loadFinished()) {
        checkpoint();
        updateFaultSchedule();
        if (endConditionMet()) {
          stopLoad();
          return;
        }
        if (System.nanoTime() >= deadline) {
          throw RunEnded.failed(
              CodeEnum.LOAD_ERROR,
              "부하가 설정한 시간("
                  + loadDuration().toSeconds()
                  + "초)과 유예 시간("
                  + properties.runningGrace()
                  + ") 안에 끝나지 않았습니다.");
        }
        Thread.sleep(properties.pollInterval());
      }
    }

    /** load-runner 와 같은 기준이다: 최소 1초, rampSeconds + holdSeconds. */
    private Duration loadDuration() {
      var load = detail.getSettings().getLoad();
      return Duration.ofSeconds(Math.max(1, load.getRampSeconds() + load.getHoldSeconds()));
    }

    private boolean endConditionMet() {
      try {
        RunStatus status = scenarioClient.runStatus(targetUrl, runId);
        return status != null && Boolean.TRUE.equals(status.getEndConditionMet());
      } catch (RestClientException e) {
        log.debug("run {}: status poll failed: {}", runId, e.getMessage());
        return false;
      }
    }

    private void postprocess() throws InterruptedException {
      ScenarioDetail scenario = run.scenario();
      if (!Boolean.TRUE.equals(scenario.getManifest().getPostprocess().getSupported())) {
        return;
      }
      checkpoint();
      Duration timeout = postprocessTimeout(scenario);
      long deadline = deadlineAfter(timeout);
      startPhase(Task.POSTPROCESS, null, deadline, CodeEnum.POSTPROCESS_TIMEOUT);
      TaskStatus status =
          poll(
                  () ->
                      scenarioClient.taskStatus(
                          targetUrl, runId, Task.POSTPROCESS, TaskStatus.class),
                  s -> s.getState() != TaskState.RUNNING,
                  deadline,
                  this::checkpoint)
              .orElseThrow(() ->
                  RunEnded.failed(
                      CodeEnum.POSTPROCESS_TIMEOUT,
                      "후처리가 제한 시간(" + timeout.toSeconds() + "초) 안에 끝나지 않았습니다."));
      if (status.getState() == TaskState.FAILED) {
        throw RunEnded.failed(CodeEnum.LOAD_ERROR, "후처리 실패: " + status.getMessage());
      }
    }

    /** manifest 의 timeoutSettingId 가 가리키는 설정(실험 값, 없으면 manifest 기본값). 둘 다 없으면 설정 파일 값. */
    private Duration postprocessTimeout(ScenarioDetail scenario) {
      String settingId = scenario.getManifest().getPostprocess().getTimeoutSettingId();
      if (settingId == null) {
        return properties.postprocessTimeout();
      }
      Object value =
          detail.getSettings().getSettings() == null
              ? null
              : detail.getSettings().getSettings().get(settingId);
      if (value == null) {
        value =
            scenario.getManifest().getSettings().stream()
                .filter(s -> settingId.equals(s.getId()))
                .map(SettingDefinition::getDefaultValue)
                .findFirst()
                .orElse(null);
      }
      return value instanceof Number seconds
          ? Duration.ofSeconds(seconds.longValue())
          : properties.postprocessTimeout();
    }

    private void verify() throws InterruptedException {
      // 취소 API 와 같은 잠금 안에서 마지막으로 취소를 확인하고 VERIFYING 으로 들어간다. 그 뒤로는 킬 스위치만 받는다.
      synchronized (run) {
        checkpoint();
        tracker.advance(run, RunState.VERIFYING);
        verifying = true;
      }
      clearFault();
      sleepInterruptibly(properties.verifyGrace());
      long deadline = deadlineAfter(properties.verifyTimeout());
      startPhase(Task.VERIFY, null, deadline, CodeEnum.VERIFY_ERROR);
      VerifyStatus status =
          poll(
                  () ->
                      scenarioClient.taskStatus(targetUrl, runId, Task.VERIFY, VerifyStatus.class),
                  s -> s.getState() != TaskState.RUNNING,
                  deadline,
                  this::checkpoint)
              .orElseThrow(() ->
                  RunEnded.failed(
                      CodeEnum.VERIFY_ERROR,
                      "정합성 검증이 제한 시간(" + properties.verifyTimeout() + ") 안에 끝나지 않았습니다."));
      if (status.getState() == TaskState.FAILED) {
        throw RunEnded.failed(CodeEnum.VERIFY_ERROR, "정합성 검증 실패: " + status.getMessage());
      }
      // 검증식이 통과하지 못한 것(passed=false)은 실험 실패가 아니다. 기준선은 실패가 예상된다(manifest
      // verificationExpectedToFail).
      detail.setVerification(status.getResult());
    }

    /** 단계 제한 시간 안에 작업을 시작하지 못하면(일시 오류가 이어지면) 그 단계의 제한 시간 초과로 끝낸다. 4xx 는 그대로 던진다. */
    private void startPhase(Task task, Object body, long deadline, CodeEnum timeoutCode)
        throws InterruptedException {
      try {
        startTask(targetUrl, runId, task, body, deadline, this::checkpoint);
      } catch (ResourceAccessException | HttpServerErrorException e) {
        throw RunEnded.failed(timeoutCode, task + " 요청이 제한 시간 안에 받아들여지지 않았습니다: " + e.getMessage());
      }
    }

    private void sleepInterruptibly(Duration duration) throws InterruptedException {
      long deadline = System.nanoTime() + duration.toNanos();
      while (System.nanoTime() < deadline) {
        checkpoint();
        Thread.sleep(Math.min(properties.pollInterval().toMillis(), duration.toMillis()));
      }
    }

    /** 킬 스위치가 취소보다 앞선다. VERIFYING 에 들어간 뒤에는 취소를 받지 않는다(기능 명세 §4.2). */
    private void checkpoint() {
      if (run.abortRequested()) {
        throw new RunEnded(RunState.ABORTED, CodeEnum.KILL_SWITCH, "킬 스위치로 실험이 중단되었습니다.");
      }
      if (!verifying && run.cancelRequested()) {
        throw new RunEnded(RunState.CANCELLED, CodeEnum.CANCELLED_BY_USER, "사용자가 실험을 취소했습니다.");
      }
    }

    /**
     * ERROR_RATE 만 시나리오 {@code PUT faults} 로 건다. LATENCY · DISCONNECT 는 Toxiproxy 가 만드는데 장애 주입 모듈의
     * Toxiproxy 연동이 아직 없다. 장애 없이 돈 실험이 장애 실험으로 저장되지 않게 부하 전에 실패로 끝낸다(장애 조건 설정 형식 §5).
     */
    private void checkFaultSupported() {
      List<FaultCondition> faults = detail.getFaults();
      if (faults != null && faults.size() > 1) {
        throw RunEnded.failed(CodeEnum.FAULT_INJECTION_FAILED, "장애는 실험마다 하나까지 걸 수 있습니다.");
      }
      if (fault != null && fault.getKind() != FaultKind.ERROR_RATE) {
        throw RunEnded.failed(
            CodeEnum.FAULT_INJECTION_FAILED,
            fault.getKind() + " 장애는 아직 적용할 수 없습니다(Toxiproxy 연동 전).");
      }
    }

    private void updateFaultSchedule() {
      if (fault == null) {
        return;
      }
      int elapsed = (int) Duration.ofNanos(System.nanoTime() - loadStartNanos).toSeconds();
      if (!faultApplied && elapsed >= fault.getStartAtSecond()) {
        applyFault(elapsed);
      }
      Integer duration = fault.getDurationSeconds();
      if (faultApplied
          && !faultCleared
          && duration != null
          && elapsed >= fault.getStartAtSecond() + duration) {
        clearFault();
      }
    }

    private void applyFault(int elapsedSecond) {
      try {
        scenarioClient.applyFault(targetUrl, runId, fault);
      } catch (RestClientException e) {
        throw RunEnded.failed(CodeEnum.FAULT_INJECTION_FAILED, "장애 적용 실패: " + e.getMessage());
      }
      faultApplied = true;
      run.faultApplied(elapsedSecond);
    }

    /** 적용한 장애가 없어도 부른다. 계약상 몇 번 불러도 204 다. */
    private void clearFault() {
      ignoreFailure("DELETE faults", runId, () -> scenarioClient.clearFaults(targetUrl, runId));
      if (faultApplied && !faultCleared) {
        faultCleared = true;
        run.faultCleared(elapsedSeconds());
      }
    }

    private int elapsedSeconds() {
      return loadStarted
          ? (int) Duration.ofNanos(System.nanoTime() - loadStartNanos).toSeconds()
          : 0;
    }

    private void stopLoad() {
      ignoreFailure("load-runner stop", runId, () -> loadRunner.stop(runId));
    }

    /**
     * 부하 중지, 장애 해제, 그때까지의 지표 요약(§4.2 종료 상태). 한 단계가 실패해도 나머지는 한다.
     *
     * @param shuttingDown 서비스 종료 중이면 마지막 서버 지표를 기다리지 않는다
     */
    private void cleanUp(boolean shuttingDown) {
      if (loadStarted && !run.loadFinished()) {
        stopLoad();
      }
      clearFault();
      try {
        detail.setSummary(
            RunSummaryCalculator.summarize(run.samples(), settledMetrics(shuttingDown)));
      } catch (RuntimeException e) {
        log.warn("run {}: summarizing metrics failed", runId, e);
      }
    }

    /** 대상이 reset 에서 실험의 시계열을 지울 수 있어 reset 전에 읽는다. */
    private SettledMetrics settledMetrics(boolean shuttingDown) {
      ServerMetrics metrics = run.serverMetrics();
      if (metrics == null) {
        return SettledMetrics.NONE;
      }
      return shuttingDown ? metrics.unsettled() : metrics.settle(loadSeconds());
    }

    /** 실제로 부하를 준 시간. 부하가 끝난 것을 늦게 알았으면 load-runner 가 알린 때까지만 센다. */
    private double loadSeconds() {
      Long finished = run.loadFinishedNanos();
      long end = finished == null ? loadEndNanos : Math.min(finished, loadEndNanos);
      return (end - loadStartNanos) / 1e9;
    }

    private static CodeEnum failureCode(RunState state) {
      return switch (state) {
        case PREPARING -> CodeEnum.PREPARE_FAILED;
        case VERIFYING -> CodeEnum.VERIFY_ERROR;
        default -> CodeEnum.LOAD_ERROR;
      };
    }
  }
}
