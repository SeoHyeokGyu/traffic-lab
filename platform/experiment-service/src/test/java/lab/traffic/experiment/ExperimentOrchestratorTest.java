package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import lab.traffic.contract.model.CreateRunsRequest;
import lab.traffic.contract.model.EndReason;
import lab.traffic.contract.model.FaultCondition;
import lab.traffic.contract.model.FaultKind;
import lab.traffic.contract.model.LatencyPercentiles;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.OutcomeCounts;
import lab.traffic.contract.model.Phase;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.RunStateEvent;
import lab.traffic.contract.model.StrategySelection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.discovery.DiscoveryClient;
import org.springframework.web.ErrorResponseException;

class ExperimentOrchestratorTest {

  private static final Duration WAIT = Duration.ofSeconds(8);

  private FakeScenarioServer server;
  private final InMemoryRunStore store = new InMemoryRunStore();
  private final List<ExperimentOrchestrator> started = new ArrayList<>();
  private ScenarioRegistryService registry;

  @AfterEach
  void tearDown() {
    started.forEach(ExperimentOrchestrator::stop);
    if (server != null) {
      server.close();
    }
  }

  @Test
  void executesFullScenarioLifecycleAgainstTargetAndLoadRunner() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.SUBSCRIPTION_MANIFEST);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, subscriptionRequest(Map.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.COMPLETED);
    assertThat(detail.getVerification()).isNotNull();
    assertThat(detail.getVerification().getPassed()).isTrue();
    // reset 은 종료 상태를 저장한 뒤에 보낸다.
    awaitRequest("POST reset");
    assertThat(server.requests()).contains("POST postprocess", "POST verify");
  }

  @Test
  void cancelDuringPreparingEndsCancelledAndCleansUp() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("prepare", "RUNNING");
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitState(orchestrator, runId, RunState.PREPARING);
    awaitRequest("GET prepare");
    orchestrator.cancelRun(runId);

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.CANCELLED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.CANCELLED_BY_USER);
    awaitRequest("POST reset");
    assertThat(server.requests()).contains("DELETE faults").doesNotContain("POST start");
  }

  @Test
  void cancelDuringRunningStopsLoadAndEndsCancelled() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitState(orchestrator, runId, RunState.RUNNING);
    orchestrator.cancelRun(runId);

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.CANCELLED);
    awaitRequest("POST reset");
    // 하나는 cancelRun 이 바로, 하나는 실행 스레드의 정리 단계가 보낸다.
    awaitCount("POST stop", 2);
    assertThat(server.requests()).contains("DELETE faults");
  }

  @Test
  void killSwitchDuringPreparingAbortsRunAndCleansUp() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("prepare", "RUNNING");
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitRequest("GET prepare");
    orchestrator.engageKillSwitch();

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.ABORTED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.KILL_SWITCH);
    awaitRequest("POST reset");
    assertThat(server.requests()).contains("DELETE faults").doesNotContain("POST start");
  }

  @Test
  void killSwitchDuringRunningStopsLoadAndAbortsRun() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of(errorRateFault(0)), 0, 5));
    awaitState(orchestrator, runId, RunState.RUNNING);
    orchestrator.engageKillSwitch();

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.ABORTED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.KILL_SWITCH);
    awaitRequest("POST reset");
    awaitCount("POST stop", 2);
    assertThat(server.requests()).contains("DELETE faults");
  }

  @Test
  void shutdownDuringRunningStopsLoadAndClearsFault() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of(errorRateFault(0)), 0, 30));
    // 부하 시작 응답을 받고 상태 확인 반복에 들어간 뒤에 종료한다.
    awaitState(orchestrator, runId, RunState.RUNNING);
    awaitRequest("GET status");
    long deletesBefore = server.requests().stream().filter("DELETE faults"::equals).count();

    orchestrator.stop();

    assertStoppedAndLeftInProgress(runId, RunState.RUNNING, deletesBefore);
  }

  @Test
  void shutdownDuringBlockingHttpCallStillStopsLoadAndClearsFault() throws Exception {
    // 인터럽트가 HTTP 호출(load-runner start) 중에 닿으면 InterruptedException 이 아니라 RestClientException 으로 나오고
    // 인터럽트 표시만 남는다. 그 표시가 남은 채 정리하면 stop · DELETE faults 가 보내지지도 않고 실패한다.
    server =
        new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST)
            .endConditionMet(false)
            .delay("/start", 2_000);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of(errorRateFault(0)), 0, 30));
    awaitRequest("POST start");
    long deletesBefore = server.requests().stream().filter("DELETE faults"::equals).count();

    orchestrator.stop();

    assertStoppedAndLeftInProgress(runId, RunState.RUNNING, deletesBefore);
  }

  @Test
  void shutdownDuringFaultApplyIsNotRecordedAsFaultFailure() throws Exception {
    // PUT faults 중에 닿은 인터럽트는 "장애 적용 실패"로 보인다. 그 결과를 저장하면 다시 떠도 reset 을 보내지 않는다.
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).delay("/faults", 500);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of(errorRateFault(0))));
    awaitRequest("PUT faults");

    orchestrator.stop();

    assertThat(store.findTransitions(runId).getLast().to()).isEqualTo(RunState.PREPARING);
    assertThat(server.requests()).contains("DELETE faults").doesNotContain("POST reset");
  }

  @Test
  void restartAfterShutdownFailsRunOnceAndResetsSoNextRunIsAccepted() throws Exception {
    server =
        new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST)
            .endConditionMet(false)
            .rejectPrepareUntilReset();
    ExperimentOrchestrator first = newOrchestrator(fastProperties());
    UUID interrupted = createRun(first, ticketingRequest(List.of(), 0, 30));
    awaitState(first, interrupted, RunState.RUNNING);
    awaitRequest("GET status");
    first.stop();
    server.endConditionMet(true);

    ExperimentOrchestrator restarted = newOrchestrator(fastProperties());
    UUID next = createRun(restarted, ticketingRequest(List.of()));

    assertThat(awaitTerminal(restarted, next).getState()).isEqualTo(RunState.COMPLETED);
    assertThat(restarted.getRun(interrupted).orElseThrow().getState()).isEqualTo(RunState.FAILED);
    assertThat(store.findTransitions(interrupted))
        .extracting(RunStore.RunTransition::to)
        .containsExactly(RunState.QUEUED, RunState.PREPARING, RunState.RUNNING, RunState.FAILED);
    assertThat(server.resetCount(interrupted)).isEqualTo(1);
  }

  @Test
  void shutdownDuringResetKeepsCompletedResult() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("reset", "RUNNING");
    ExperimentOrchestrator first = newOrchestrator(fastProperties());
    UUID runId = createRun(first, ticketingRequest(List.of()));
    awaitRequest("GET reset");

    first.stop();
    ExperimentOrchestrator restarted = newOrchestrator(fastProperties());

    assertThat(restarted.getRun(runId).orElseThrow().getState()).isEqualTo(RunState.COMPLETED);
    assertThat(store.findTransitions(runId).getLast().to()).isEqualTo(RunState.COMPLETED);
  }

  @Test
  void shutdownDuringCleanUpStillSavesCompletedResult() throws Exception {
    // 결과가 정해진 뒤 정리 단계의 DELETE faults 중에 종료하고, 첫 저장도 실패한다.
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).delay("/faults", 500);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    store.failTerminalSaves(1);
    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    // 하나는 VERIFYING 에 들어갈 때, 하나는 정리 단계가 보낸다.
    awaitCount("DELETE faults", 2);

    orchestrator.stop();

    assertThat(store.findTransitions(runId).getLast().to()).isEqualTo(RunState.COMPLETED);
  }

  @Test
  void interruptWhileSavingTerminalStateStillSavesCompletedResult() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    store.interruptNextSaveTo(RunState.COMPLETED);

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitTerminal(orchestrator, runId);
    orchestrator.stop();

    assertThat(store.findTransitions(runId).getLast().to()).isEqualTo(RunState.COMPLETED);
  }

  @Test
  void shutdownDuringCleanUpOfFailedRunLeavesItForRestartToReset() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).delay("/faults", 500);
    server.taskStates("prepare", "FAILED");
    ExperimentOrchestrator first = newOrchestrator(fastProperties());
    UUID runId = createRun(first, ticketingRequest(List.of()));
    awaitRequest("DELETE faults");

    first.stop();
    assertThat(store.findTransitions(runId).getLast().to()).isEqualTo(RunState.PREPARING);
    assertThat(server.requests()).doesNotContain("POST reset");

    newOrchestrator(fastProperties());
    awaitRequest("POST reset");
    assertThat(store.findTransitions(runId).getLast().to()).isEqualTo(RunState.FAILED);
  }

  @Test
  void interruptWhileSavingPreparingDoesNotSendPrepare() throws Exception {
    // DB 에는 QUEUED 로 남아 다음 기동이 정리하지 않는다. 대상이 이 runId 를 잡고 있으면 안 된다.
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    store.interruptNextSaveTo(RunState.PREPARING);

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitState(orchestrator, runId, RunState.PREPARING);
    orchestrator.stop();

    assertThat(store.findTransitions(runId))
        .extracting(RunStore.RunTransition::to)
        .containsExactly(RunState.QUEUED);
    assertThat(server.requests()).doesNotContain("POST prepare");
  }

  /** 종료 때는 부하 · 장애만 멈추고 진행 중 상태로 남긴다. 다시 뜰 때 그 상태를 보고 reset 까지 정리한다. */
  private void assertStoppedAndLeftInProgress(UUID runId, RunState state, long deletesBefore) {
    assertThat(store.findAll())
        .filteredOn(d -> d.getRunId().equals(runId))
        .singleElement()
        .satisfies(d -> assertThat(d.getState()).isEqualTo(state));
    assertThat(store.findTransitions(runId).getLast().to()).isEqualTo(state);
    List<String> requests = server.requests();
    assertThat(requests).contains("POST stop").doesNotContain("POST reset");
    assertThat(requests.stream().filter("DELETE faults"::equals).count())
        .isGreaterThan(deletesBefore);
    assertThat(requests.lastIndexOf("DELETE faults")).isGreaterThan(requests.indexOf("POST stop"));
  }

  @Test
  void prepareFailureClearsFaultsAndResets() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("prepare", "FAILED");
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.PREPARE_FAILED);
    awaitRequest("POST reset");
    assertThat(server.requests()).contains("DELETE faults");
  }

  @Test
  void cancelArrivingAsRunEntersVerifyingIsIgnored() throws Exception {
    // 취소 API 가 RUNNING 을 본 뒤 실행 스레드가 VERIFYING 으로 들어가고, 그다음 취소 신호가 늦게 닿는 경우를 흉내 낸다.
    // VERIFYING 은 취소를 받지 않는다(기능 명세 §4.2).
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    AtomicReference<ExperimentOrchestrator> ref = new AtomicReference<>();
    RunSseHub lateCancel =
        new RunSseHub() {
          @Override
          public void publishState(UUID runId, RunStateEvent event) {
            if (event.getState() == RunState.VERIFYING) {
              ref.get().require(runId).requestCancel();
            }
            super.publishState(runId, event);
          }
        };
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties(), lateCancel);
    ref.set(orchestrator);

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.COMPLETED);
  }

  @Test
  void cancelDuringVerifyingIsRejected() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("verify", "RUNNING", "RUNNING", "RUNNING", "RUNNING", "SUCCEEDED");
    ExperimentOrchestrator orchestrator =
        newOrchestrator(fastProperties().withVerifyTimeout(Duration.ofSeconds(5)));

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitState(orchestrator, runId, RunState.VERIFYING);

    assertThatThrownBy(() -> orchestrator.cancelRun(runId))
        .isInstanceOf(ErrorResponseException.class);
    assertThat(awaitTerminal(orchestrator, runId).getState()).isEqualTo(RunState.COMPLETED);
  }

  @Test
  void runningPastDurationPlusGraceEndsFailed() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    // 부하 1초 + 유예 0.3초가 지나도 load-runner 가 complete 를 보내지 않는다.
    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.LOAD_ERROR);
    assertThat(server.requests()).contains("POST stop");
  }

  @Test
  void loadRunnerStartTimeoutStillSendsStop() throws Exception {
    // load-runner 가 부하는 시작했지만 응답이 읽기 제한 시간(0.8초)을 넘긴다.
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).delay("/start", 2_000);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.LOAD_ERROR);
    awaitRequest("POST stop");
  }

  @Test
  void unresponsiveTargetTimesOutInsteadOfHanging() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).delay("/prepare", 5_000);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.PREPARE_FAILED);
    // 응답 제한 시간(0.8초)을 넘긴 POST 를 준비 제한 시간(2초) 안에서 다시 보낸 뒤 끝낸다.
    assertThat(server.requests().stream().filter("POST prepare"::equals).count())
        .isGreaterThanOrEqualTo(2);
  }

  @Test
  void transientTaskStartErrorsAreRetried() throws Exception {
    server =
        new FakeScenarioServer(FakeScenarioServer.SUBSCRIPTION_MANIFEST)
            .fail("POST prepare", 503)
            .fail("POST postprocess", 502)
            .fail("POST verify", 503, 503);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, subscriptionRequest(Map.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.COMPLETED);
  }

  @Test
  void rejectedTaskStartFailsWithoutRetrying() throws Exception {
    server =
        new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).fail("POST prepare", 400);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.PREPARE_FAILED);
    assertThat(server.requests().stream().filter("POST prepare"::equals).count()).isEqualTo(1);
  }

  @Test
  void postprocessPastScenarioTimeoutEndsFailed() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.SUBSCRIPTION_MANIFEST);
    server.taskStates("postprocess", "RUNNING");
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId =
        createRun(orchestrator, subscriptionRequest(Map.of("postprocessTimeoutSeconds", 1)));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.POSTPROCESS_TIMEOUT);
  }

  @Test
  void waitsForResetBeforeStartingNextRun() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("reset", "RUNNING", "RUNNING", "SUCCEEDED");
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    var batch = orchestrator.createRuns(ticketingRequest(List.of()).repeat(2));
    UUID second = batch.getRuns().get(1).getRunId();
    awaitTerminal(orchestrator, second);

    List<String> requests = server.requests();
    int secondPrepare = requests.lastIndexOf("POST prepare");
    long resetPollsBefore =
        requests.subList(0, secondPrepare).stream().filter("GET reset"::equals).count();
    assertThat(resetPollsBefore).isGreaterThanOrEqualTo(3);
  }

  @Test
  void appliesFaultAtEndOfPreparingAndClearsItBeforeVerify() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of(errorRateFault(0))));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.COMPLETED);
    List<String> requests = server.requests();
    assertThat(requests.indexOf("PUT faults")).isBetween(0, requests.indexOf("POST start"));
    assertThat(requests.indexOf("DELETE faults"))
        .isGreaterThan(requests.indexOf("POST start"))
        .isLessThan(requests.indexOf("POST verify"));
  }

  @Test
  void appliesScheduledFaultDuringRunningAndMarksSamplesFaultActive() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    UUID runId = createRun(orchestrator, ticketingRequest(List.of(errorRateFault(1)), 0, 5));

    awaitRequest("PUT faults");
    // 서버가 PUT 을 받은 뒤 실행 스레드가 적용 시각을 남기기까지 틈이 있다. 실행 스레드는 적용 시각을 남긴 뒤 다음 GET status 를 보낸다.
    awaitRequestAfter("GET status", "PUT faults");
    orchestrator.acceptLoadRunnerMetrics(runId, sample(runId, 3, 10, 5.0, 5.0, 5.0));
    orchestrator.markLoadRunnerComplete(runId);

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.COMPLETED);
    assertThat(orchestrator.getRunMetrics(runId).getFirst().getFaultActive()).isTrue();
    List<String> requests = server.requests();
    assertThat(requests.indexOf("PUT faults")).isGreaterThan(requests.indexOf("POST start"));
    assertThat(requests).contains("DELETE faults");
  }

  @Test
  void faultKindWithoutInjectorFailsInsteadOfRunningWithoutFault() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    FaultCondition latency =
        new FaultCondition(FaultKind.LATENCY, "payment-api", 0).latencyMillis(100);

    UUID runId = createRun(orchestrator, ticketingRequest(List.of(latency)));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode())
        .isEqualTo(EndReason.CodeEnum.FAULT_INJECTION_FAILED);
    assertThat(server.requests()).doesNotContain("POST start").contains("DELETE faults");
  }

  @Test
  void faultApplyErrorEndsFailedWithFaultInjectionFailed() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).faultPutStatus(404);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of(errorRateFault(0))));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode())
        .isEqualTo(EndReason.CodeEnum.FAULT_INJECTION_FAILED);
  }

  @Test
  void killSwitchDuringVerifyingAbortsRun() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("verify", "RUNNING");
    ExperimentOrchestrator orchestrator =
        newOrchestrator(fastProperties().withVerifyTimeout(Duration.ofSeconds(30)));

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitState(orchestrator, runId, RunState.VERIFYING);
    orchestrator.engageKillSwitch();

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.ABORTED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.KILL_SWITCH);
    awaitRequest("POST reset");
    // 하나는 VERIFYING 에 들어갈 때, 하나는 정리 단계가 보낸다.
    awaitCount("DELETE faults", 2);
  }

  @Test
  void verifyTimeoutEndsFailedWithVerifyError() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("verify", "RUNNING");
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.VERIFY_ERROR);
  }

  @Test
  void verifyTaskFailureEndsFailedWithVerifyError() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("verify", "FAILED");
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.FAILED);
    assertThat(detail.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.VERIFY_ERROR);
    awaitRequest("POST reset");
    awaitCount("DELETE faults", 2);
  }

  @Test
  void summaryLatencyWeighsWindowsByRequestCount() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    UUID runId = createRun(orchestrator, ticketingRequest(List.of(), 0, 5));

    awaitRequest("POST start");
    // 1,000건이 100ms, 10건이 1,000ms. 합친 분포의 p50 · p99 는 100ms 다.
    orchestrator.acceptLoadRunnerMetrics(runId, sample(runId, 1, 1000, 100.0, 100.0, 100.0));
    orchestrator.acceptLoadRunnerMetrics(runId, sample(runId, 2, 10, 1000.0, 1000.0, 1000.0));
    orchestrator.markLoadRunnerComplete(runId);

    RunDetail detail = awaitTerminal(orchestrator, runId);
    LatencyPercentiles latency = detail.getSummary().getLatencyMillis();
    assertThat(latency.getP50()).isEqualTo(100.0);
    assertThat(latency.getP95()).isEqualTo(100.0);
    assertThat(latency.getP99()).isEqualTo(100.0);
  }

  @Test
  void exceptionWhileSummarizingStillEndsRunAndResets() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    UUID runId = createRun(orchestrator, ticketingRequest(List.of(), 0, 5));

    awaitRequest("POST start");
    orchestrator.acceptLoadRunnerMetrics(runId, throwingSample(runId, new IllegalStateException()));
    orchestrator.markLoadRunnerComplete(runId);

    RunDetail detail = awaitTerminal(orchestrator, runId);
    assertThat(detail.getState()).isEqualTo(RunState.COMPLETED);
    awaitRequest("POST reset");
  }

  @Test
  void errorDuringCleanUpStillEndsRunAndWorkerKeepsRunning() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    UUID first = createRun(orchestrator, ticketingRequest(List.of(), 0, 5));

    awaitRequest("POST start");
    orchestrator.acceptLoadRunnerMetrics(first, throwingSample(first, new AssertionError("boom")));
    orchestrator.markLoadRunnerComplete(first);

    assertThat(awaitTerminal(orchestrator, first).getState()).isEqualTo(RunState.COMPLETED);
    server.endConditionMet(true);
    UUID second = createRun(orchestrator, ticketingRequest(List.of()));
    assertThat(awaitTerminal(orchestrator, second).getState()).isEqualTo(RunState.COMPLETED);
  }

  @Test
  void persistsRunAndEveryStateTransition() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitTerminal(orchestrator, runId);

    assertThat(store.findAll())
        .singleElement()
        .satisfies(d -> {
          assertThat(d.getState()).isEqualTo(RunState.COMPLETED);
          assertThat(d.getSummary()).isNotNull();
        });
    List<RunStore.RunTransition> transitions = store.findTransitions(runId);
    assertThat(transitions)
        .extracting(RunStore.RunTransition::from, RunStore.RunTransition::to)
        .containsExactly(
            tuple(null, RunState.QUEUED),
            tuple(RunState.QUEUED, RunState.PREPARING),
            tuple(RunState.PREPARING, RunState.RUNNING),
            tuple(RunState.RUNNING, RunState.VERIFYING),
            tuple(RunState.VERIFYING, RunState.COMPLETED));
    assertThat(transitions.getLast().reason().getCode()).isEqualTo(EndReason.CodeEnum.COMPLETED);
    assertThat(transitions).allSatisfy(t -> assertThat(t.occurredAt()).isNotNull());
  }

  @Test
  void retriesTerminalStateSaveAfterTransientDbFailure() throws Exception {
    // 종료 상태가 저장되지 않으면 다시 뜰 때 진행 중으로 읽혀 COMPLETED 실험이 FAILED 로 덮인다.
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    store.failTerminalSaves(1);

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitTerminal(orchestrator, runId);

    long deadline = System.nanoTime() + WAIT.toNanos();
    while (store.findTransitions(runId).getLast().to() != RunState.COMPLETED
        && System.nanoTime() < deadline) {
      Thread.sleep(20);
    }
    assertThat(store.findTransitions(runId).getLast().to()).isEqualTo(RunState.COMPLETED);
  }

  @Test
  void cancelledQueuedRunRecordsSingleTerminalTransition() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    server.taskStates("prepare", "RUNNING");
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());

    var batch = orchestrator.createRuns(ticketingRequest(List.of()).repeat(2));
    UUID queued = batch.getRuns().get(1).getRunId();
    orchestrator.cancelRun(queued);

    assertThat(store.findTransitions(queued))
        .extracting(RunStore.RunTransition::to)
        .containsExactly(RunState.QUEUED, RunState.CANCELLED);
  }

  @Test
  void restartLoadsHistoryAndFailsUnfinishedRuns() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    ExperimentOrchestrator first = newOrchestrator(fastProperties());
    UUID completed = createRun(first, ticketingRequest(List.of()));
    awaitTerminal(first, completed);
    RunDetail running = persistedRun(RunState.RUNNING);
    int resetsBefore = (int) server.requests().stream().filter("POST reset"::equals).count();

    ExperimentOrchestrator restarted = newOrchestrator(fastProperties());

    RunDetail recovered = awaitTerminal(restarted, running.getRunId());
    assertThat(recovered.getState()).isEqualTo(RunState.FAILED);
    assertThat(recovered.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.LOAD_ERROR);
    assertThat(restarted.getRun(completed).orElseThrow().getState()).isEqualTo(RunState.COMPLETED);
    assertThat(restarted.listRuns(RunFilter.NONE, 0).getTotal()).isEqualTo(2);
    assertThat(store.findTransitions(running.getRunId()))
        .extracting(RunStore.RunTransition::from, RunStore.RunTransition::to)
        .containsExactly(tuple(RunState.RUNNING, RunState.FAILED));
    awaitCount("POST reset", resetsBefore + 1);
    assertThat(server.requests()).contains("POST stop", "DELETE faults");
  }

  @Test
  void restartCleanupWaitsForTargetToBeDiscovered() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    RunDetail running = persistedRun(RunState.RUNNING);
    // 기동 직후에는 Eureka 에 대상 인스턴스가 아직 없다.
    AtomicBoolean registered = new AtomicBoolean();
    newOrchestrator(fastProperties(), new RunSseHub(), ticketingDiscovery(registered));
    Thread.sleep(300);
    registered.set(true);

    awaitRequest("DELETE faults");
    awaitRequest("POST reset");
    assertThat(store.findTransitions(running.getRunId()))
        .extracting(RunStore.RunTransition::to)
        .containsExactly(RunState.FAILED);
  }

  @Test
  void unavailableScenarioStillAcceptsAndCompletesRuns() throws Exception {
    // available 은 화면 표시다. 등록은 대상의 validate 가 판단한다.
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    AtomicBoolean registered = new AtomicBoolean(true);
    ExperimentOrchestrator orchestrator =
        newOrchestrator(fastProperties(), new RunSseHub(), ticketingDiscovery(registered));
    assertThat(ticketingAvailable()).isTrue();
    registered.set(false);
    assertThat(ticketingAvailable()).isFalse();

    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

    assertThat(awaitTerminal(orchestrator, runId).getState()).isEqualTo(RunState.COMPLETED);
  }

  @Test
  void runCompletesAfterItsScenarioBecomesUnavailable() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    AtomicBoolean registered = new AtomicBoolean(true);
    ExperimentOrchestrator orchestrator =
        newOrchestrator(fastProperties(), new RunSseHub(), ticketingDiscovery(registered));
    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitState(orchestrator, runId, RunState.RUNNING);

    registered.set(false);
    assertThat(ticketingAvailable()).isFalse();
    server.endConditionMet(true);

    assertThat(awaitTerminal(orchestrator, runId).getState()).isEqualTo(RunState.COMPLETED);
  }

  private boolean ticketingAvailable() {
    return registry.getScenario("ticketing").orElseThrow().getAvailable();
  }

  /** registered 가 참일 때만 이 서버를 ticketing-service 인스턴스로 알려 준다. */
  private DiscoveryClient ticketingDiscovery(AtomicBoolean registered) {
    DiscoveryClient discovery = mock(DiscoveryClient.class);
    ServiceInstance instance =
        new DefaultServiceInstance(
            "ticketing-1", "ticketing-service", "127.0.0.1", server.port(), false);
    when(discovery.getInstances(anyString()))
        .thenAnswer(call ->
            registered.get() && "ticketing-service".equals(call.getArgument(0))
                ? List.of(instance)
                : List.of());
    return discovery;
  }

  @Test
  void deleteRunRemovesItFromStore() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    ExperimentOrchestrator orchestrator = newOrchestrator(fastProperties());
    UUID runId = createRun(orchestrator, ticketingRequest(List.of()));
    awaitTerminal(orchestrator, runId);

    orchestrator.deleteRun(runId);

    assertThat(store.findAll()).isEmpty();
    assertThat(orchestrator.getRun(runId)).isEmpty();
  }

  @Test
  void summaryTakesServerMetricsSettledAfterPostprocess() throws Exception {
    // 5.2 의 배정 지표는 부하가 끝난 뒤 후처리에서 정해진다.
    server =
        new FakeScenarioServer(FakeScenarioServer.SUBSCRIPTION_MANIFEST).endConditionMet(false);
    try (FakePrometheus prometheus = new FakePrometheus()) {
      prometheus.answer(query -> {
        boolean processed = server.received("POST postprocess");
        if (query.contains("subscription_allocation_progress")) {
          return processed ? "1" : "0";
        }
        return processed && query.contains("subscription_allocation_duration_millis")
            ? "1234"
            : FakePrometheus.EMPTY;
      });
      ExperimentOrchestrator orchestrator =
          newOrchestrator(fastProperties().withPrometheus(prometheus));
      UUID runId = createRun(orchestrator, subscriptionRequest(Map.of()));
      awaitRequest("POST start");
      orchestrator.acceptLoadRunnerMetrics(runId, sample(runId, 1, 10, 5.0, 5.0, 5.0));
      orchestrator.markLoadRunnerComplete(runId);

      RunDetail detail = awaitTerminal(orchestrator, runId);

      assertThat(detail.getState()).isEqualTo(RunState.COMPLETED);
      assertThat(detail.getSummary().getScenario())
          .containsEntry("allocationProgress", 1.0)
          .containsEntry("allocationDuration", 1234.0);
    }
  }

  @Test
  void settledServerMetricsAreReadBeforeReset() throws Exception {
    // 5.1 은 reset 에서 실험의 시계열을 지운다.
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST);
    try (FakePrometheus prometheus = new FakePrometheus()) {
      prometheus.answer(query ->
          query.contains("ticketing_double_sold") && !server.received("POST reset")
              ? "3"
              : FakePrometheus.EMPTY);
      ExperimentOrchestrator orchestrator =
          newOrchestrator(fastProperties().withPrometheus(prometheus));

      UUID runId = createRun(orchestrator, ticketingRequest(List.of()));

      // load-runner 가 1초 지표를 하나도 보내지 않아도 읽은 값은 남는다.
      assertThat(awaitTerminal(orchestrator, runId).getSummary().getScenario())
          .containsEntry("doubleSold", 3.0);
    }
  }

  @Test
  void slowPrometheusDelaysNeitherCallbacksNorTheRun() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    try (FakePrometheus prometheus = new FakePrometheus().delay(5_000)) {
      ExperimentOrchestrator orchestrator =
          newOrchestrator(
              fastProperties()
                  .withPrometheus(prometheus)
                  .withSettledTimeout(Duration.ofMillis(300)));
      UUID runId = createRun(orchestrator, ticketingRequest(List.of(), 0, 5));
      awaitRequest("POST start");

      long startedAt = System.nanoTime();
      orchestrator.acceptLoadRunnerMetrics(runId, sample(runId, 1, 10, 5.0, 5.0, 5.0));
      assertThat(Duration.ofNanos(System.nanoTime() - startedAt))
          .isLessThan(Duration.ofMillis(300));

      orchestrator.markLoadRunnerComplete(runId);
      assertThat(awaitTerminal(orchestrator, runId).getState()).isEqualTo(RunState.COMPLETED);
      awaitRequest("POST reset");
      assertThat(Duration.ofNanos(System.nanoTime() - startedAt)).isLessThan(Duration.ofSeconds(4));
    }
  }

  @ParameterizedTest
  @ValueSource(strings = {"COMPLETED", "CANCELLED", "ABORTED", "FAILED"})
  void stopsReadingServerMetricsHoweverTheRunEnds(String end) throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    try (FakePrometheus prometheus = new FakePrometheus()) {
      ExperimentOrchestrator orchestrator =
          newOrchestrator(fastProperties().withPrometheus(prometheus));
      UUID runId = createRun(orchestrator, ticketingRequest(List.of(), 0, 1));
      awaitRequest("POST start");
      awaitQueries(prometheus);
      switch (end) {
        case "COMPLETED" -> orchestrator.markLoadRunnerComplete(runId);
        case "CANCELLED" -> orchestrator.cancelRun(runId);
        case "ABORTED" -> orchestrator.engageKillSwitch();
        default -> {
          // 부하 시간과 유예를 넘겨 실패한다.
        }
      }

      assertThat(awaitTerminal(orchestrator, runId).getState()).isEqualTo(RunState.valueOf(end));
      assertNoMoreQueries(prometheus);
    }
  }

  @Test
  void shutdownStopsReadingServerMetricsWithoutASettledQuery() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    try (FakePrometheus prometheus = new FakePrometheus().answer(query -> "1")) {
      ExperimentOrchestrator orchestrator =
          newOrchestrator(fastProperties().withPrometheus(prometheus));
      createRun(orchestrator, ticketingRequest(List.of(), 0, 60));
      awaitExpiredTotalRead(prometheus);

      orchestrator.stop();

      assertNoMoreQueries(prometheus);
      // 부하 중에 카운터가 있는지 한 번 본 것뿐이다. 종료 조회를 했으면 둘이다.
      assertThat(prometheus.queries().stream().filter(EXPIRED_TOTAL)).hasSize(1);
    }
  }

  @Test
  void ratesAreDividedByTheTimeLoadActuallyRan() throws Exception {
    server = new FakeScenarioServer(FakeScenarioServer.TICKETING_MANIFEST).endConditionMet(false);
    // 상태 조회에 묶여 부하가 끝난 것을 늦게 알아도 load-runner 가 알린 때까지만 센다.
    server.delay("/status", 700);
    try (FakePrometheus prometheus = new FakePrometheus().answer(query -> "90")) {
      ExperimentOrchestrator orchestrator =
          newOrchestrator(fastProperties().withPrometheus(prometheus));
      long before = System.nanoTime();
      UUID runId = createRun(orchestrator, ticketingRequest(List.of(), 0, 60));
      awaitExpiredTotalRead(prometheus);
      orchestrator.markLoadRunnerComplete(runId);
      double atMost = (System.nanoTime() - before) / 1e9;

      assertThat(awaitTerminal(orchestrator, runId).getSummary().getScenario().get("expiredHolds"))
          .isGreaterThanOrEqualTo(90 / atMost);
    }
  }

  // --- helpers ---

  private static final Predicate<String> EXPIRED_TOTAL =
      query -> query.startsWith("sum(ticketing_hold_expired_total");

  /** 카운터를 본 뒤 그다음 조회까지 왔으면 앞의 답은 반영됐다. */
  private static void awaitExpiredTotalRead(FakePrometheus prometheus) throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (prometheus.queries().stream().dropWhile(EXPIRED_TOTAL.negate()).count() < 2) {
      assertThat(System.nanoTime()).as("expired total not read").isLessThan(deadline);
      Thread.sleep(5);
    }
  }

  private static void awaitQueries(FakePrometheus prometheus) throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (prometheus.queries().isEmpty() && System.nanoTime() < deadline) {
      Thread.sleep(5);
    }
    assertThat(prometheus.queries()).isNotEmpty();
  }

  /** 20ms 마다 읽으므로 조회 스레드가 남아 있으면 그사이 늘어난다. 이미 보낸 조회가 닿을 시간은 먼저 준다. */
  private static void assertNoMoreQueries(FakePrometheus prometheus) throws InterruptedException {
    Thread.sleep(50);
    int before = prometheus.queries().size();
    Thread.sleep(200);
    assertThat(prometheus.queries()).hasSize(before);
  }

  static TestProperties fastProperties() {
    return new TestProperties();
  }

  /** 테스트가 몇 초 안에 끝나도록 시간 설정을 줄인 값. */
  record TestProperties(Duration verifyTimeout, String prometheusUrl, Duration settledTimeout) {
    TestProperties() {
      this(Duration.ofMillis(400), "", Duration.ofSeconds(2));
    }

    TestProperties withVerifyTimeout(Duration value) {
      return new TestProperties(value, prometheusUrl, settledTimeout);
    }

    TestProperties withPrometheus(FakePrometheus prometheus) {
      return new TestProperties(verifyTimeout, prometheus.baseUrl(), settledTimeout);
    }

    TestProperties withSettledTimeout(Duration value) {
      return new TestProperties(verifyTimeout, prometheusUrl, value);
    }

    ExperimentProperties build(String loadRunnerUrl) {
      return new ExperimentProperties(
          loadRunnerUrl,
          Duration.ofMillis(500),
          Duration.ofMillis(800),
          Duration.ofMillis(20),
          Duration.ofSeconds(2),
          Duration.ofSeconds(2),
          Duration.ofMillis(300),
          Duration.ZERO,
          verifyTimeout,
          Duration.ofSeconds(2),
          Duration.ofSeconds(3),
          prometheusUrl,
          Duration.ofMillis(20),
          settledTimeout);
    }
  }

  private ExperimentOrchestrator newOrchestrator(TestProperties testProperties) {
    return newOrchestrator(testProperties, new RunSseHub());
  }

  private ExperimentOrchestrator newOrchestrator(TestProperties testProperties, RunSseHub sseHub) {
    return newOrchestrator(testProperties, sseHub, null);
  }

  /** discovery 가 있으면 대상 주소를 Eureka 로만 찾는다(설정 주소 없음). */
  private ExperimentOrchestrator newOrchestrator(
      TestProperties testProperties, RunSseHub sseHub, DiscoveryClient discovery) {
    ExperimentProperties properties = testProperties.build(server.baseUrl());
    var http = ExperimentHttpConfig.restClient(properties);
    @SuppressWarnings("unchecked")
    ObjectProvider<DiscoveryClient> provider = mock(ObjectProvider.class);
    when(provider.getIfAvailable()).thenReturn(discovery);
    String url = discovery == null ? server.baseUrl() : "";
    registry = new ScenarioRegistryService(provider, http, url, url, "");
    ExperimentOrchestrator orchestrator =
        new ExperimentOrchestrator(registry, sseHub, store, properties, http);
    orchestrator.start();
    started.add(orchestrator);
    return orchestrator;
  }

  private RunDetail persistedRun(RunState state) {
    RunDetail detail =
        new RunDetail(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "ticketing",
            new StrategySelection("seat-hold", "no-lock"),
            state,
            "operator",
            java.time.OffsetDateTime.now(),
            ticketingRequest(List.of()).getRun(),
            "2026-12-05.2");
    store.save(detail);
    return detail;
  }

  private static UUID createRun(ExperimentOrchestrator orchestrator, CreateRunsRequest request) {
    return orchestrator.createRuns(request).getRuns().getFirst().getRunId();
  }

  private static CreateRunsRequest ticketingRequest(List<FaultCondition> faults) {
    return ticketingRequest(faults, 0, 1);
  }

  private static CreateRunsRequest ticketingRequest(
      List<FaultCondition> faults, int rampSeconds, int holdSeconds) {
    return new CreateRunsRequest(
            "ticketing",
            new RunSettings(
                "2026-12-05.2",
                new StrategySelection("seat-hold", "no-lock"),
                Map.of(),
                new LoadSettings(
                    LoadMode.FIXED_RATE, LoadShape.RAMP_HOLD, 10, rampSeconds, holdSeconds)),
            1)
        .faults(faults);
  }

  private static CreateRunsRequest subscriptionRequest(Map<String, Object> settings) {
    return new CreateRunsRequest(
        "subscription",
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("intake", "direct-db"),
            settings,
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10)),
        1);
  }

  private static FaultCondition errorRateFault(int startAtSecond) {
    return new FaultCondition(FaultKind.ERROR_RATE, "payment-api", startAtSecond)
        .errorRatePercent(50);
  }

  private static MetricSample sample(
      UUID runId, int second, int success, double p50, double p95, double p99) {
    return new MetricSample(
        runId,
        second,
        Phase.HOLD,
        false,
        new OutcomeCounts(success, 0, 0, 0),
        (double) success,
        (double) success,
        new LatencyPercentiles().p50(p50).p95(p95).p99(p99),
        0.0,
        0.0,
        0.0,
        10,
        Map.of());
  }

  /** 요약을 만들 때 읽는 phase 에서 던지는 지표. 정리 단계의 예외를 흉내 낸다. */
  private static MetricSample throwingSample(UUID runId, Throwable failure) {
    MetricSample base = sample(runId, 1, 10, 5.0, 5.0, 5.0);
    return new MetricSample(
        base.getRunId(),
        base.getSecond(),
        base.getPhase(),
        base.getFaultActive(),
        base.getOutcomes(),
        base.getTps(),
        base.getSuccessTps(),
        base.getLatencyMillis(),
        base.getErrorRate(),
        base.getRejectionRate(),
        base.getContentionRate(),
        base.getActiveVirtualUsers(),
        base.getScenario()) {
      @Override
      public Phase getPhase() {
        if (failure instanceof Error error) {
          throw error;
        }
        throw (RuntimeException) failure;
      }
    };
  }

  private static RunDetail awaitTerminal(ExperimentOrchestrator orchestrator, UUID runId)
      throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (!orchestrator.isTerminal(runId) && System.nanoTime() < deadline) {
      Thread.sleep(20);
    }
    RunDetail detail = orchestrator.getRun(runId).orElseThrow();
    assertThat(orchestrator.isTerminal(runId))
        .as("run should be terminal, state=%s", detail.getState())
        .isTrue();
    return detail;
  }

  private static void awaitState(ExperimentOrchestrator orchestrator, UUID runId, RunState state)
      throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (orchestrator.getRun(runId).orElseThrow().getState() != state
        && System.nanoTime() < deadline) {
      Thread.sleep(5);
    }
    assertThat(orchestrator.getRun(runId).orElseThrow().getState()).isEqualTo(state);
  }

  private void awaitCount(String request, int count) throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (server.requests().stream().filter(request::equals).count() < count
        && System.nanoTime() < deadline) {
      Thread.sleep(5);
    }
    assertThat(server.requests().stream().filter(request::equals).count())
        .isGreaterThanOrEqualTo(count);
  }

  private void awaitRequestAfter(String request, String earlier) throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (!requestedAfter(request, earlier) && System.nanoTime() < deadline) {
      Thread.sleep(5);
    }
    assertThat(requestedAfter(request, earlier)).as("%s after %s", request, earlier).isTrue();
  }

  private boolean requestedAfter(String request, String earlier) {
    List<String> requests = server.requests();
    int from = requests.indexOf(earlier);
    return from >= 0 && requests.subList(from + 1, requests.size()).contains(request);
  }

  private void awaitRequest(String request) throws InterruptedException {
    long deadline = System.nanoTime() + WAIT.toNanos();
    while (!server.received(request) && System.nanoTime() < deadline) {
      Thread.sleep(5);
    }
    assertThat(server.requests()).contains(request);
  }
}
