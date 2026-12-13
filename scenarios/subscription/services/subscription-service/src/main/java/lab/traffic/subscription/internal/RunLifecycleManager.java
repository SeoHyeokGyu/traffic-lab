package lab.traffic.subscription.internal;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunStatus;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.TaskStatus;
import lab.traffic.contract.model.VerifyStatus;
import lab.traffic.subscription.allocation.AllocationStrategy;
import lab.traffic.subscription.intake.IntakeStrategy;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Component;
import org.springframework.web.ErrorResponseException;

/**
 * 단일 실험 수명주기(prepare -> running -> postprocess -> verify -> reset) 및 202 비동기 작업 멱등성 관리자.
 *
 * <p>// TODO: 가상 스레드 비동기 실행 및 runId 별 TaskStatus/ActiveRunContext 상태를 관리하도록 확장한다.
 */
@Component
public class RunLifecycleManager {

  private static final String NOT_IMPLEMENTED = "not implemented";

  private final Map<String, IntakeStrategy> intakeStrategies;
  private final Map<String, AllocationStrategy> allocationStrategies;
  private final SubscriptionVerifier verifier;
  private final SubscriptionRepository subscriptionRepository;
  private final SubscriptionMetrics metrics;
  private final AtomicReference<UUID> currentRun = new AtomicReference<>();

  public RunLifecycleManager(
      List<IntakeStrategy> intakeStrategies,
      List<AllocationStrategy> allocationStrategies,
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
    this.verifier = verifier;
    this.subscriptionRepository = subscriptionRepository;
    this.metrics = metrics;
  }

  // TODO: 이전 데이터 정리, 전략 선택, 공모주 회차 초기화를 비동기로 실행한다.
  public TaskStatus startPrepare(UUID runId, RunSettings runSettings) {
    if (!currentRun.compareAndSet(null, runId) && !runId.equals(currentRun.get())) {
      throw conflict(runId);
    }
    return done(runId);
  }

  public TaskStatus getPrepare(UUID runId) {
    requireCurrent(runId);
    return done(runId);
  }

  // TODO: 청약 실행 중 상태(마감 여부 등)를 반환한다.
  public RunStatus getRunStatus(UUID runId) {
    requireCurrent(runId);
    return new RunStatus(runId, false);
  }

  // TODO: IntakeStrategy.awaitFlush() 대기 후 AllocationStrategy 배정 배치를 비동기로 실행한다.
  public TaskStatus startPostprocess(UUID runId) {
    requireCurrent(runId);
    return done(runId);
  }

  public TaskStatus getPostprocess(UUID runId) {
    requireCurrent(runId);
    return done(runId);
  }

  // TODO: SubscriptionVerifier 정합성 검증을 비동기로 실행한다.
  public TaskStatus startVerify(UUID runId) {
    requireCurrent(runId);
    return done(runId);
  }

  public VerifyStatus getVerify(UUID runId) {
    requireCurrent(runId);
    return new VerifyStatus(runId, TaskState.SUCCEEDED)
        .message(NOT_IMPLEMENTED)
        .result(verifier.verify(runId));
  }

  // TODO: DB 정리 및 전략/컨슈머 상태 초기화를 비동기로 실행한다.
  public TaskStatus startReset(UUID runId) {
    currentRun.compareAndSet(runId, null);
    subscriptionRepository.deleteByRunId(runId);
    return done(runId);
  }

  public TaskStatus getReset(UUID runId) {
    return done(runId);
  }

  private void requireCurrent(UUID runId) {
    if (!runId.equals(currentRun.get())) {
      throw problem(HttpStatus.NOT_FOUND, "준비된 실험이 아니다: " + runId);
    }
  }

  private static ErrorResponseException conflict(UUID runId) {
    return problem(HttpStatus.CONFLICT, "다른 실험이 준비 중이거나 실행 중이다. 요청한 runId: " + runId);
  }

  private static ErrorResponseException problem(HttpStatus status, String detail) {
    return new ErrorResponseException(
        status, ProblemDetail.forStatusAndDetail(status, detail), null);
  }

  private static TaskStatus done(UUID runId) {
    var now = OffsetDateTime.now();
    return new TaskStatus(runId, TaskState.SUCCEEDED).progress(1.0).startedAt(now).finishedAt(now);
  }
}
