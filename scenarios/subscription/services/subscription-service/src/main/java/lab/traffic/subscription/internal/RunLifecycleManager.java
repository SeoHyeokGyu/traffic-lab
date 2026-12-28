package lab.traffic.subscription.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import lab.traffic.contract.model.Axis;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunStatus;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.TaskStatus;
import lab.traffic.contract.model.VerifyResult;
import lab.traffic.contract.model.VerifyStatus;
import lab.traffic.subscription.allocation.AllocationStrategy;
import lab.traffic.subscription.domain.ActiveRunContext;
import lab.traffic.subscription.intake.IntakeStrategy;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

/** 단일 실험 수명주기(prepare -> running -> postprocess -> verify -> reset) 및 202 비동기 작업 멱등성 관리자. */
@Slf4j
@Component
public class RunLifecycleManager {

  private enum Phase {
    PREPARE,
    POSTPROCESS,
    VERIFY,
    RESET
  }

  private final Map<String, IntakeStrategy> intakeStrategies;
  private final Map<String, AllocationStrategy> allocationStrategies;
  private final ScenarioManifest scenarioManifest;
  private final SubscriptionVerifier verifier;
  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;

  private final AtomicReference<UUID> currentRun = new AtomicReference<>();
  private final AtomicReference<ActiveRunContext> activeContext = new AtomicReference<>();
  private final Map<Phase, TaskStatus> phaseStatuses = new ConcurrentHashMap<>();
  private final Map<Phase, Thread> phaseThreads = new ConcurrentHashMap<>();
  private final Map<UUID, VerifyResult> verifyResults = new ConcurrentHashMap<>();

  public RunLifecycleManager(
      List<IntakeStrategy> intakeStrategies,
      List<AllocationStrategy> allocationStrategies,
      ScenarioManifest scenarioManifest,
      SubscriptionVerifier verifier,
      SubscriptionRepository subscriptionRepository,
      SubscriptionMetrics metrics) {
    this.intakeStrategies =
        intakeStrategies.stream()
            .collect(Collectors.toUnmodifiableMap(IntakeStrategy::strategyId, Function.identity()));
    this.allocationStrategies =
        allocationStrategies.stream()
            .collect(
                Collectors.toUnmodifiableMap(AllocationStrategy::strategyId, Function.identity()));
    this.scenarioManifest = scenarioManifest;
    this.verifier = verifier;
    this.subscriptionRepository = subscriptionRepository;
    this.metrics = metrics;
  }

  /**
   * 실험 데이터를 초기화하고 선택된 접수 전략 워커를 비동기로 준비한다. 동일 runId 재요청은 멱등하게 처리하고, 다른 실험이 실행 중이면 409 Conflict 를
   * 반환한다.
   */
  public TaskStatus startPrepare(UUID runId, RunSettings runSettings) {
    // 한 번에 실험 하나만 허용한다. 다른 runId 가 점유 중이면 409 Conflict 를 반환한다.
    if (!currentRun.compareAndSet(null, runId) && !runId.equals(currentRun.get())) {
      throw conflict(runId);
    }
    // 같은 runId 로 재요청이 오면 새로 시작하지 않고 현재 상태를 그대로 돌려준다(멱등성).
    TaskStatus existing = phaseStatuses.get(Phase.PREPARE);
    if (existing != null && runId.equals(existing.getRunId())) {
      return existing;
    }

    ActiveRunContext context = buildContext(runId, runSettings);
    if (!intakeStrategies.containsKey(context.getIntakeStrategyId())) {
      releaseCurrentRun(runId);
      throw problem(HttpStatus.BAD_REQUEST, "지원하지 않는 접수 전략입니다: " + context.getIntakeStrategyId());
    }
    if (!allocationStrategies.containsKey(context.getAllocationStrategyId())) {
      releaseCurrentRun(runId);
      throw problem(
          HttpStatus.BAD_REQUEST, "지원하지 않는 배정 전략입니다: " + context.getAllocationStrategyId());
    }

    phaseStatuses.clear();
    verifyResults.clear();
    TaskStatus running = runningStatus(runId);
    phaseStatuses.put(Phase.PREPARE, running);

    Thread.ofVirtual()
        .name("prepare-" + runId)
        .start(
            () -> {
              long startedNanos = System.nanoTime();
              try {
                subscriptionRepository.deleteByRunId(runId);
                subscriptionRepository.createRound(context);
                activeContext.set(context);
                intakeStrategies.get(context.getIntakeStrategyId()).start(context);
                metrics.updatePendingCount(runId, 0L);
                metrics.updateAllocationProgress(runId, 0.0);
                phaseStatuses.put(Phase.PREPARE, succeededStatus(runId, running.getStartedAt()));
                log.info(
                    "run_summary phase=PREPARE state=SUCCEEDED runId={} intake={} allocation={}"
                        + " durationMs={}",
                    runId,
                    context.getIntakeStrategyId(),
                    context.getAllocationStrategyId(),
                    elapsedMillis(startedNanos));
              } catch (Exception e) {
                log.warn("run {}: prepare failed", runId, e);
                activeContext.compareAndSet(context, null);
                releaseCurrentRun(runId);
                phaseStatuses.put(
                    Phase.PREPARE, failedStatus(runId, running.getStartedAt(), e.getMessage()));
              }
            });
    return running;
  }

  public TaskStatus getPrepare(UUID runId) {
    requireCurrentOrRecorded(runId, Phase.PREPARE);
    return phaseStatuses.get(Phase.PREPARE);
  }

  /** 마감 시각 + 마감 후 요청 구간 경과 여부를 확인해 부하 종료 조건 충족 상태를 반환한다. */
  public RunStatus getRunStatus(UUID runId) {
    ActiveRunContext ctx = requireActiveContext(runId);
    // 마감 시각 + 마감 후 요청 확인 구간(afterDeadlineSeconds)까지 지나면 부하 종료 조건을 충족한 것으로 본다.
    OffsetDateTime endThreshold = ctx.getDeadlineAt().plusSeconds(ctx.getAfterDeadlineSeconds());
    boolean endConditionMet = !OffsetDateTime.now().isBefore(endThreshold);
    return new RunStatus(runId, endConditionMet);
  }

  /** 미저장 버퍼를 모두 비운 뒤 배정 배치 및 환불액 계산을 비동기로 실행한다. */
  public TaskStatus startPostprocess(UUID runId) {
    ActiveRunContext ctx = requireActiveContext(runId);
    TaskStatus existing = phaseStatuses.get(Phase.POSTPROCESS);
    if (existing != null) {
      return existing;
    }

    TaskStatus running = runningStatus(runId);
    phaseStatuses.put(Phase.POSTPROCESS, running);

    Thread.ofVirtual()
        .name("postprocess-" + runId)
        .start(
            () -> {
              Thread current = Thread.currentThread();
              phaseThreads.put(Phase.POSTPROCESS, current);
              long startedNanos = System.nanoTime();
              try {
                // 비동기 접수 전략(Kafka/메모리/Redis Streams)의 미저장 버퍼가 모두 DB 에 반영된 뒤 배정을 시작한다.
                IntakeStrategy intake = intakeStrategies.get(ctx.getIntakeStrategyId());
                long pendingBeforeFlush = intake.pendingCount();
                long flushStartNanos = System.nanoTime();
                intake.awaitFlush(runId);
                long awaitFlushMs = elapsedMillis(flushStartNanos);
                long pendingAfterFlush = intake.pendingCount();

                long allocateStartNanos = System.nanoTime();
                AllocationStrategy allocation =
                    allocationStrategies.get(ctx.getAllocationStrategyId());
                allocation.allocate(
                    ctx,
                    progress ->
                        phaseStatuses.computeIfPresent(
                            Phase.POSTPROCESS, (p, s) -> s.progress(progress)));
                long allocateMs = elapsedMillis(allocateStartNanos);
                phaseStatuses.put(
                    Phase.POSTPROCESS, succeededStatus(runId, running.getStartedAt()));
                log.info(
                    "run_summary phase=POSTPROCESS state=SUCCEEDED runId={} intake={} allocation={}"
                        + " pendingBeforeFlush={} pendingAfterFlush={} awaitFlushMs={}"
                        + " allocateMs={} durationMs={}",
                    runId,
                    ctx.getIntakeStrategyId(),
                    ctx.getAllocationStrategyId(),
                    pendingBeforeFlush,
                    pendingAfterFlush,
                    awaitFlushMs,
                    allocateMs,
                    elapsedMillis(startedNanos));
              } catch (Exception e) {
                log.warn("run {}: postprocess failed", runId, e);
                phaseStatuses.put(
                    Phase.POSTPROCESS, failedStatus(runId, running.getStartedAt(), e.getMessage()));
              } finally {
                phaseThreads.remove(Phase.POSTPROCESS, current);
              }
            });
    return running;
  }

  public TaskStatus getPostprocess(UUID runId) {
    requireCurrentOrRecorded(runId, Phase.POSTPROCESS);
    return phaseStatuses.get(Phase.POSTPROCESS);
  }

  /** 7종 정합성 검증을 비동기로 시작한다. */
  public TaskStatus startVerify(UUID runId) {
    ActiveRunContext ctx = requireActiveContext(runId);
    TaskStatus existing = phaseStatuses.get(Phase.VERIFY);
    if (existing != null) {
      return existing;
    }

    TaskStatus running = runningStatus(runId);
    phaseStatuses.put(Phase.VERIFY, running);

    Thread.ofVirtual()
        .name("verify-" + runId)
        .start(
            () -> {
              Thread current = Thread.currentThread();
              phaseThreads.put(Phase.VERIFY, current);
              long startedNanos = System.nanoTime();
              try {
                VerifyResult result = verifier.verify(ctx);
                verifyResults.put(runId, result);
                phaseStatuses.put(Phase.VERIFY, succeededStatus(runId, running.getStartedAt()));
                log.info(
                    "run_summary phase=VERIFY state=SUCCEEDED runId={} passed={} checks={}"
                        + " durationMs={}",
                    runId,
                    Optional.ofNullable(result).map(VerifyResult::getPassed).orElse(null),
                    Optional.ofNullable(result).map(r -> r.getChecks().size()).orElse(0),
                    elapsedMillis(startedNanos));
              } catch (Exception e) {
                log.warn("run {}: verify failed", runId, e);
                phaseStatuses.put(
                    Phase.VERIFY, failedStatus(runId, running.getStartedAt(), e.getMessage()));
              } finally {
                phaseThreads.remove(Phase.VERIFY, current);
              }
            });
    return running;
  }

  public VerifyStatus getVerify(UUID runId) {
    requireCurrentOrRecorded(runId, Phase.VERIFY);
    TaskStatus task = phaseStatuses.get(Phase.VERIFY);
    VerifyStatus status = new VerifyStatus(runId, task.getState()).message(task.getMessage());
    if (task.getState() == TaskState.SUCCEEDED) {
      status.result(verifyResults.get(runId));
    }
    return status;
  }

  /** 접수 전략 워커와 DB 데이터를 정리하고 단일 실험 점유를 해제한다. */
  public TaskStatus startReset(UUID runId) {
    TaskStatus existing = phaseStatuses.get(Phase.RESET);
    if (existing != null && runId.equals(existing.getRunId())) {
      return existing;
    }

    TaskStatus running = runningStatus(runId);
    phaseStatuses.put(Phase.RESET, running);

    Thread.ofVirtual()
        .name("reset-" + runId)
        .start(
            () -> {
              long startedNanos = System.nanoTime();
              TaskStatus finalStatus;
              try {
                interruptPhase(Phase.POSTPROCESS);
                interruptPhase(Phase.VERIFY);
                ActiveRunContext ctx = activeContext.get();
                if (ctx != null && runId.equals(ctx.getRunId())) {
                  activeContext.compareAndSet(ctx, null);
                  intakeStrategies.get(ctx.getIntakeStrategyId()).reset(runId);
                }
                subscriptionRepository.deleteByRunId(runId);
                verifyResults.remove(runId);
                finalStatus = succeededStatus(runId, running.getStartedAt());
              } catch (Exception e) {
                log.warn("run {}: reset failed", runId, e);
                finalStatus = failedStatus(runId, running.getStartedAt(), e.getMessage());
              }
              // GET /reset 이 완료 상태를 반환하기 전에 단일 실험 점유를 먼저 해제해 다음 prepare 와의 레이스를 막는다.
              releaseCurrentRun(runId);
              phaseStatuses.put(Phase.RESET, finalStatus);
              log.info(
                  "run_summary phase=RESET state={} runId={} durationMs={}",
                  finalStatus.getState(),
                  runId,
                  elapsedMillis(startedNanos));
            });
    return running;
  }

  public TaskStatus getReset(UUID runId) {
    TaskStatus status = phaseStatuses.get(Phase.RESET);
    if (status == null || !runId.equals(status.getRunId())) {
      return succeededStatus(runId, OffsetDateTime.now());
    }
    return status;
  }

  public Optional<ActiveRunContext> activeContext() {
    return Optional.ofNullable(activeContext.get());
  }

  public IntakeStrategy activeIntakeStrategy() {
    ActiveRunContext ctx = activeContext.get();
    if (ctx == null) {
      throw new IllegalStateException("활성화된 청약 실험이 없습니다.");
    }
    return intakeStrategies.get(ctx.getIntakeStrategyId());
  }

  private ActiveRunContext buildContext(UUID runId, RunSettings runSettings) {
    String intakeId = defaultStrategy("intake", "direct-db");
    String allocationId = defaultStrategy("allocation", "single-batch");
    if (runSettings != null && runSettings.getStrategy() != null) {
      String axis = runSettings.getStrategy().getAxisId();
      String selected = runSettings.getStrategy().getStrategyId();
      if ("intake".equals(axis) && selected != null) {
        intakeId = selected;
      } else if ("allocation".equals(axis) && selected != null) {
        allocationId = selected;
      }
    }

    Map<String, Object> settings =
        runSettings == null || runSettings.getSettings() == null
            ? Map.of()
            : runSettings.getSettings();
    long totalShares = longValue(settings, "totalShares", 10_000L);
    long maxSharesPerUser = longValue(settings, "maxSharesPerUser", 100L);
    long sharePrice = longValue(settings, "sharePrice", 10_000L);
    long deadlineSeconds = longValue(settings, "deadlineSeconds", 60L);
    long afterDeadlineSeconds = longValue(settings, "afterDeadlineSeconds", 10L);
    int kafkaConsumers = (int) longValue(settings, "kafkaConsumerCount", 3L);
    int kafkaBatch = (int) longValue(settings, "kafkaBatchSize", 100L);
    int inMemoryBatch = (int) longValue(settings, "inMemoryBatchSize", 100L);
    long inMemoryFlushMs = longValue(settings, "inMemoryFlushIntervalMillis", 100L);
    int redisStreamBatch = (int) longValue(settings, "redisStreamBatchSize", 100L);
    int allocationPartitions = (int) longValue(settings, "allocationPartitions", 4L);

    OffsetDateTime deadlineAt = OffsetDateTime.now().plusSeconds(Math.max(1L, deadlineSeconds));
    return new ActiveRunContext(
        runId,
        intakeId,
        allocationId,
        totalShares,
        maxSharesPerUser,
        sharePrice,
        deadlineAt,
        afterDeadlineSeconds,
        kafkaConsumers,
        kafkaBatch,
        inMemoryBatch,
        inMemoryFlushMs,
        redisStreamBatch,
        allocationPartitions);
  }

  private String defaultStrategy(String axisId, String fallback) {
    return scenarioManifest
        .find()
        .map(Manifest::getAxes)
        .flatMap(
            axes ->
                axes.stream()
                    .filter(axis -> axis.getId().equals(axisId))
                    .map(Axis::getFixedStrategyId)
                    .findFirst())
        .orElse(fallback);
  }

  private ActiveRunContext requireActiveContext(UUID runId) {
    ActiveRunContext ctx = activeContext.get();
    if (ctx == null || !runId.equals(ctx.getRunId())) {
      throw problem(HttpStatus.NOT_FOUND, "준비된 실험이 아니다: " + runId);
    }
    return ctx;
  }

  private void requireCurrentOrRecorded(UUID runId, Phase phase) {
    TaskStatus status = phaseStatuses.get(phase);
    if (status == null || !runId.equals(status.getRunId())) {
      throw problem(HttpStatus.NOT_FOUND, "준비된 실험이 아니다: " + runId);
    }
  }

  private static long longValue(Map<String, Object> settings, String key, long defaultValue) {
    Object raw = settings.get(key);
    if (raw instanceof Number number) {
      return number.longValue();
    }
    if (raw instanceof String text && !text.isBlank()) {
      try {
        return Long.parseLong(text.trim());
      } catch (NumberFormatException ignored) {
        return defaultValue;
      }
    }
    return defaultValue;
  }

  /** AtomicReference.compareAndSet 은 참조(==)를 비교하므로 HTTP 요청마다 새로 역직렬화되는 UUID 는 equals 로 해제한다. */
  private void releaseCurrentRun(UUID runId) {
    currentRun.updateAndGet(holder -> runId.equals(holder) ? null : holder);
  }

  private void interruptPhase(Phase phase) {
    Thread thread = phaseThreads.remove(phase);
    if (thread != null) {
      thread.interrupt();
    }
  }

  private ErrorResponseException conflict(UUID runId) {
    UUID holder = currentRun.get();
    String phases =
        phaseStatuses.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .map(e -> e.getKey() + "=" + e.getValue().getState())
            .collect(Collectors.joining(", "));
    return problem(
        HttpStatus.CONFLICT,
        "다른 실험이 준비 중이거나 실행 중이다. 요청한 runId: "
            + runId
            + ", 점유 중 runId: "
            + holder
            + ", 단계: ["
            + phases
            + "]");
  }

  private static ErrorResponseException problem(HttpStatus status, String detail) {
    return new ErrorResponseException(
        status, ProblemDetail.forStatusAndDetail(status, detail), null);
  }

  private static long elapsedMillis(long startedNanos) {
    return (System.nanoTime() - startedNanos) / 1_000_000L;
  }

  private static TaskStatus runningStatus(UUID runId) {
    return new TaskStatus(runId, TaskState.RUNNING).progress(0.0).startedAt(OffsetDateTime.now());
  }

  private static TaskStatus succeededStatus(UUID runId, OffsetDateTime startedAt) {
    return new TaskStatus(runId, TaskState.SUCCEEDED)
        .progress(1.0)
        .startedAt(startedAt)
        .finishedAt(OffsetDateTime.now());
  }

  private static TaskStatus failedStatus(UUID runId, OffsetDateTime startedAt, String message) {
    return new TaskStatus(runId, TaskState.FAILED)
        .startedAt(startedAt)
        .finishedAt(OffsetDateTime.now())
        .message(message);
  }
}
