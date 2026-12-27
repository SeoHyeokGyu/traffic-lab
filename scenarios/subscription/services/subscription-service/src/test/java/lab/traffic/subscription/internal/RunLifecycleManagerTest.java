package lab.traffic.subscription.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.contract.model.TaskState;
import lab.traffic.subscription.allocation.AllocationStrategy;
import lab.traffic.subscription.allocation.PartitionedAllocationStrategy;
import lab.traffic.subscription.allocation.SingleBatchAllocationStrategy;
import lab.traffic.subscription.intake.DirectDbIntakeStrategy;
import lab.traffic.subscription.intake.IntakeStrategy;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lab.traffic.subscription.persistence.VerificationQueryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

class RunLifecycleManagerTest {

  private final ScenarioManifest manifest = new ScenarioManifest();
  private final SubscriptionRepository subscriptionRepository = mock(SubscriptionRepository.class);
  private final VerificationQueryRepository verificationQueryRepository =
      mock(VerificationQueryRepository.class);
  private final SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
  private final IntakeStrategy directIntake =
      new DirectDbIntakeStrategy(subscriptionRepository, metrics);
  private final AllocationStrategy singleAllocation =
      new SingleBatchAllocationStrategy(subscriptionRepository, metrics);
  private final AllocationStrategy partitionedAllocation =
      new PartitionedAllocationStrategy(subscriptionRepository, metrics);

  private RunLifecycleManager newManager(SubscriptionVerifier verifier) {
    return new RunLifecycleManager(
        List.of(directIntake),
        List.of(singleAllocation, partitionedAllocation),
        manifest,
        verifier,
        subscriptionRepository,
        metrics);
  }

  @Test
  void handlesNullSettingsAllocationAxisUnsupportedAllocationAndPrepareFailure()
      throws InterruptedException {
    RunLifecycleManager manager = newManager(new SubscriptionVerifier(verificationQueryRepository));

    RunSettings badAllocation =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("allocation", "unknown-alloc"),
            Map.of(),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    assertThatThrownBy(() -> manager.startPrepare(UUID.randomUUID(), badAllocation))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));

    // prepare 중 repository 예외 발생 시 FAILED 전이 및 currentRun 해제
    doThrow(new RuntimeException("db down"))
        .doNothing()
        .when(subscriptionRepository)
        .deleteByRunId(any());
    UUID failingRunId = UUID.randomUUID();
    manager.startPrepare(failingRunId, null);
    awaitState(() -> manager.getPrepare(failingRunId).getState(), TaskState.FAILED);
    assertThat(manager.activeContext()).isEmpty();
    assertThatThrownBy(manager::activeIntakeStrategy).isInstanceOf(IllegalStateException.class);

    // 정상 prepare: allocation 축 선택 + String 설정값 파싱
    UUID runId = UUID.randomUUID();
    RunSettings allocSettings =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("allocation", "partitioned-batch"),
            Map.of("totalShares", "500", "deadlineSeconds", " ", "sharePrice", "bad"),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    manager.startPrepare(runId, allocSettings);
    awaitState(() -> manager.getPrepare(runId).getState(), TaskState.SUCCEEDED);

    var ctx = manager.activeContext().orElseThrow();
    assertThat(ctx.getAllocationStrategyId()).isEqualTo("partitioned-batch");
    assertThat(ctx.getTotalShares()).isEqualTo(500L);
    assertThat(manager.getRunStatus(runId).getEndConditionMet()).isFalse();
  }

  @Test
  void handlesNotFoundIdempotencyAndAsyncFailuresAcrossPhases() throws InterruptedException {
    SubscriptionVerifier verifier = mock(SubscriptionVerifier.class);
    RunLifecycleManager manager = newManager(verifier);
    UUID missingRunId = UUID.randomUUID();

    assertThatThrownBy(() -> manager.getPrepare(missingRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThatThrownBy(() -> manager.getRunStatus(missingRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThatThrownBy(() -> manager.startPostprocess(missingRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThatThrownBy(() -> manager.getPostprocess(missingRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThatThrownBy(() -> manager.startVerify(missingRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThatThrownBy(() -> manager.getVerify(missingRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThat(manager.getReset(missingRunId).getState()).isEqualTo(TaskState.SUCCEEDED);

    // 준비 완료 후 postprocess 실패, verify 멱등성 및 실패, reset 멱등성 및 실패 검증
    UUID runId = UUID.randomUUID();
    RunSettings immediateDeadline =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("intake", "direct-db"),
            Map.of("deadlineSeconds", 1, "afterDeadlineSeconds", 0),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    manager.startPrepare(runId, immediateDeadline);
    awaitState(() -> manager.getPrepare(runId).getState(), TaskState.SUCCEEDED);

    // 다른 runId 로 점유 중일 때 409 CONFLICT 메시지에 점유 중 runId 와 단계 정보가 포함된다.
    UUID conflictingRunId = UUID.randomUUID();
    assertThatThrownBy(() -> manager.startPrepare(conflictingRunId, immediateDeadline))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            e -> {
              assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
              assertThat(e.getBody().getDetail())
                  .contains("점유 중 runId: " + runId)
                  .contains("PREPARE=");
            });

    // postprocess 진행 중 예외 발생
    when(subscriptionRepository.findOrdersByRunId(runId))
        .thenThrow(new RuntimeException("query error"));
    var firstPost = manager.startPostprocess(runId);
    var secondPost = manager.startPostprocess(runId);
    assertThat(secondPost.getRunId()).isEqualTo(firstPost.getRunId());
    awaitState(() -> manager.getPostprocess(runId).getState(), TaskState.FAILED);

    // verify 예외 발생 -> VerifyStatus.result == null
    when(verifier.verify(any())).thenThrow(new RuntimeException("verify error"));
    var firstVerify = manager.startVerify(runId);
    var secondVerify = manager.startVerify(runId);
    assertThat(secondVerify.getRunId()).isEqualTo(firstVerify.getRunId());
    awaitState(() -> manager.getVerify(runId).getState(), TaskState.FAILED);
    assertThat(manager.getVerify(runId).getResult()).isNull();

    // endConditionMet == true 케이스 (activeContext 해제 전 확인)
    Thread.sleep(1250);
    assertThat(manager.getRunStatus(runId).getEndConditionMet()).isTrue();

    // reset 실패 후 재시도 없이 멱등 확인
    doThrow(new RuntimeException("reset error")).when(subscriptionRepository).deleteByRunId(runId);
    var firstReset = manager.startReset(runId);
    var secondReset = manager.startReset(runId);
    assertThat(secondReset.getRunId()).isEqualTo(firstReset.getRunId());
    awaitState(() -> manager.getReset(runId).getState(), TaskState.FAILED);
    assertThat(manager.getReset(runId).getState()).isEqualTo(TaskState.FAILED);

    // reset 이 실패했더라도 단일 실험 점유는 해제되어 다음 실험이 409 CONFLICT 없이 준비 가능해야 한다.
    UUID nextRunId = UUID.randomUUID();
    manager.startPrepare(nextRunId, immediateDeadline);
    awaitState(() -> manager.getPrepare(nextRunId).getState(), TaskState.SUCCEEDED);

    // postprocess 가 실행 중인 상태에서 startReset 호출 시 스레드 인터럽트 및 즉시 다음 prepare 가능
    CountDownLatch postprocessEntered = new CountDownLatch(1);
    CountDownLatch postprocessInterrupted = new CountDownLatch(1);
    when(subscriptionRepository.findOrdersByRunId(nextRunId))
        .thenAnswer(
            inv -> {
              postprocessEntered.countDown();
              try {
                Thread.sleep(5000);
              } catch (InterruptedException e) {
                postprocessInterrupted.countDown();
                throw e;
              }
              return List.of();
            });
    manager.startPostprocess(nextRunId);
    assertThat(postprocessEntered.await(2, TimeUnit.SECONDS)).isTrue();
    manager.startReset(nextRunId);
    awaitState(() -> manager.getReset(nextRunId).getState(), TaskState.SUCCEEDED);
    assertThat(postprocessInterrupted.await(2, TimeUnit.SECONDS)).isTrue();

    UUID afterInterruptRunId = UUID.randomUUID();
    manager.startPrepare(afterInterruptRunId, immediateDeadline);
    awaitState(() -> manager.getPrepare(afterInterruptRunId).getState(), TaskState.SUCCEEDED);
  }

  @Test
  void coversDifferentRunIdBranchesStrategyVariantsAndResetWithoutActiveContext()
      throws InterruptedException {
    RunLifecycleManager manager = newManager(new SubscriptionVerifier(verificationQueryRepository));

    // 활성 컨텍스트가 없을 때 startReset(runId) 호출
    UUID coldResetId = UUID.randomUUID();
    manager.startReset(coldResetId);
    awaitState(() -> manager.getReset(coldResetId).getState(), TaskState.SUCCEEDED);

    // strategy == null, axis != intake/allocation, selected == null 분기
    UUID runId = UUID.randomUUID();
    RunSettings nullStrategy =
        new RunSettings(
            "2026-12-13.1",
            null,
            null,
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    manager.startPrepare(runId, nullStrategy);
    awaitState(() -> manager.getPrepare(runId).getState(), TaskState.SUCCEEDED);
    assertThat(manager.activeIntakeStrategy()).isSameAs(directIntake);

    // 다른 runId 로 조회/시작 호출 -> 404 또는 getReset SUCCEEDED, activeContext != null && !runId.equals
    UUID otherRunId = UUID.randomUUID();
    assertThatThrownBy(() -> manager.getPrepare(otherRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThatThrownBy(() -> manager.getRunStatus(otherRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThatThrownBy(() -> manager.startPostprocess(otherRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThatThrownBy(() -> manager.startVerify(otherRunId))
        .isInstanceOf(ErrorResponseException.class);
    assertThat(manager.getReset(otherRunId).getState()).isEqualTo(TaskState.SUCCEEDED);
    manager.startReset(otherRunId);
    awaitState(() -> manager.getReset(otherRunId).getState(), TaskState.SUCCEEDED);

    // 정상 postprocess -> getPostprocess(otherRunId) 404, verify -> getVerify(otherRunId) 404
    manager.startPostprocess(runId);
    awaitState(() -> manager.getPostprocess(runId).getState(), TaskState.SUCCEEDED);
    assertThatThrownBy(() -> manager.getPostprocess(otherRunId))
        .isInstanceOf(ErrorResponseException.class);

    manager.startVerify(runId);
    awaitState(() -> manager.getVerify(runId).getState(), TaskState.SUCCEEDED);
    assertThatThrownBy(() -> manager.getVerify(otherRunId))
        .isInstanceOf(ErrorResponseException.class);

    manager.startReset(runId);
    awaitState(() -> manager.getReset(runId).getState(), TaskState.SUCCEEDED);
    // RESET 상태가 남아 있는 상태에서 다른 runId 로 getReset 조회 -> !runId.equals(status.getRunId()) 분기
    assertThat(manager.getReset(otherRunId).getState()).isEqualTo(TaskState.SUCCEEDED);

    // strategy(intake, null), strategy(allocation, null), strategy(other, "x")
    for (StrategySelection sel :
        List.of(
            new StrategySelection("intake", null),
            new StrategySelection("allocation", null),
            new StrategySelection("other", "x"))) {
      UUID id = UUID.randomUUID();
      manager.startPrepare(
          id,
          new RunSettings(
              "2026-12-13.1",
              sel,
              Map.of(),
              new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10)));
      awaitState(() -> manager.getPrepare(id).getState(), TaskState.SUCCEEDED);
      manager.startReset(id);
      awaitState(() -> manager.getReset(id).getState(), TaskState.SUCCEEDED);
    }
  }

  private static void awaitState(Supplier<TaskState> supplier, TaskState expected)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + 3000;
    while (System.currentTimeMillis() < deadline) {
      if (supplier.get() == expected) {
        return;
      }
      Thread.sleep(20);
    }
    assertThat(supplier.get()).isEqualTo(expected);
  }
}
