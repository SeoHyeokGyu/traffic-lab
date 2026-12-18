package lab.traffic.delivery.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import jakarta.validation.Validation;
import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.FaultCondition;
import lab.traffic.contract.model.FaultKind;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.contract.model.TaskState;
import lab.traffic.delivery.payment.ExternalMockClient;
import lab.traffic.delivery.repository.OrderRepository;
import lab.traffic.delivery.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

class DeliveryScenarioControllerTest {

  private final RunState runState = new RunState();
  private final StoreRepository storeRepository = mock(StoreRepository.class);
  private final OrderRepository orderRepository = mock(OrderRepository.class);
  private final ExternalMockClient externalMockClient = mock(ExternalMockClient.class);
  private final DeliveryVerifier verifier = mock(DeliveryVerifier.class);
  private DeliveryScenarioController controller;

  @BeforeEach
  void setUp() {
    controller =
        new DeliveryScenarioController(
            runState, storeRepository, orderRepository, externalMockClient, verifier);
  }

  @Test
  void manifestIsTheContractExampleAndValid() {
    var manifest = controller.getManifest().getBody();

    assertThat(manifest).isNotNull();
    assertThat(manifest.getScenarioId()).isEqualTo("delivery");
    assertThat(manifest.getFaultTargets())
        .extracting(t -> t.getId())
        .containsExactly("payment-api");
    try (var factory = Validation.buildDefaultValidatorFactory()) {
      assertThat(factory.getValidator().validate(manifest)).isEmpty();
    }
  }

  @Test
  void prepareCreatesStoresAndRejectsAnotherRun() {
    var runId = UUID.randomUUID();

    assertThat(controller.startPrepare(runId, settings()).getStatusCode())
        .isEqualTo(HttpStatus.ACCEPTED);

    // 같은 runId 로 다시 보내면(다시 보내기, 계약 문서 §2) 그대로 성공하되 데이터를 다시 건드리지 않는다.
    assertThat(controller.startPrepare(runId, settings()).getBody().getState())
        .isEqualTo(TaskState.SUCCEEDED);
    verify(storeRepository, times(1)).createStores(runId, 100);
    verify(storeRepository, times(1)).deleteByRunId(runId);
    verify(orderRepository, times(1)).deleteByRunId(runId);
    verify(externalMockClient, times(1)).resetRun(runId);
    verify(externalMockClient, times(1)).clearFault();

    assertThatThrownBy(() -> controller.startPrepare(UUID.randomUUID(), settings()))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
  }

  @Test
  void resetReleasesTheRun() {
    var runId = UUID.randomUUID();
    controller.startPrepare(runId, settings());

    controller.startReset(runId);

    assertThatThrownBy(() -> controller.getRunStatus(runId))
        .isInstanceOf(IllegalStateException.class);
    assertThat(controller.startPrepare(UUID.randomUUID(), settings()).getStatusCode())
        .isEqualTo(HttpStatus.ACCEPTED);
  }

  @Test
  void getVerifyAfterResetReturns404NotAnUnhandled500() {
    var runId = UUID.randomUUID();
    controller.startPrepare(runId, settings());
    controller.startReset(runId);

    assertThatThrownBy(() -> controller.getVerify(runId))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
  }

  @Test
  void postprocessIsNotSupported() {
    assertThat(controller.startPostprocess(UUID.randomUUID()).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void applyScenarioFaultForwardsErrorRateToExternalMock() {
    var runId = UUID.randomUUID();
    controller.startPrepare(runId, settings());
    var fault = new FaultCondition(FaultKind.ERROR_RATE, "payment-api", 20).errorRatePercent(30);

    var response = controller.applyScenarioFault(runId, fault);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    verify(externalMockClient).applyFault(runId, 30);
  }

  @Test
  void applyScenarioFaultRejectsLatencyAndDisconnect() {
    var runId = UUID.randomUUID();
    controller.startPrepare(runId, settings());
    var fault = new FaultCondition(FaultKind.LATENCY, "payment-api", 20).latencyMillis(500);

    assertThatThrownBy(() -> controller.applyScenarioFault(runId, fault))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
    verify(externalMockClient, never()).applyFault(any(), anyInt());
  }

  @Test
  void applyScenarioFaultRejectsAStaleRunId() {
    var preparedRunId = UUID.randomUUID();
    controller.startPrepare(preparedRunId, settings());
    var staleRunId = UUID.randomUUID();
    var fault = new FaultCondition(FaultKind.ERROR_RATE, "payment-api", 20).errorRatePercent(30);

    assertThatThrownBy(() -> controller.applyScenarioFault(staleRunId, fault))
        .isInstanceOf(IllegalStateException.class);
    verify(externalMockClient, never()).applyFault(any(), anyInt());
  }

  @Test
  void clearScenarioFaultsRejectsAStaleRunId() {
    var preparedRunId = UUID.randomUUID();
    controller.startPrepare(preparedRunId, settings());
    var staleRunId = UUID.randomUUID();

    assertThatThrownBy(() -> controller.clearScenarioFaults(staleRunId))
        .isInstanceOf(IllegalStateException.class);
  }

  private static RunSettings settings() {
    var load = new LoadSettings(LoadMode.FIXED_RATE, LoadShape.RAMP_HOLD, 10, 0, 10);
    return new RunSettings(
        "2026-12-18.1",
        new StrategySelection("payment-protection", "timeout-only"),
        Map.of(),
        load);
  }
}
