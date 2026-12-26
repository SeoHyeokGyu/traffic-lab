package lab.traffic.subscription.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.validation.Validation;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.contract.model.TaskState;
import lab.traffic.subscription.allocation.SingleBatchAllocationStrategy;
import lab.traffic.subscription.intake.DirectDbIntakeStrategy;
import lab.traffic.subscription.metrics.SubscriptionMetrics;
import lab.traffic.subscription.persistence.SubscriptionRepository;
import lab.traffic.subscription.persistence.VerificationQueryRepository;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

class SubscriptionScenarioControllerTest {

  private final ScenarioManifest manifest = new ScenarioManifest();
  private final SettingsValidator validator = new SettingsValidator(manifest);
  private final SubscriptionRepository subscriptionRepository = mock(SubscriptionRepository.class);
  private final VerificationQueryRepository verificationQueryRepository =
      mock(VerificationQueryRepository.class);
  private final SubscriptionMetrics metrics = new SubscriptionMetrics(new SimpleMeterRegistry());
  private final RunLifecycleManager lifecycleManager =
      new RunLifecycleManager(
          List.of(new DirectDbIntakeStrategy(subscriptionRepository, metrics)),
          List.of(new SingleBatchAllocationStrategy(subscriptionRepository, metrics)),
          manifest,
          new SubscriptionVerifier(verificationQueryRepository),
          subscriptionRepository,
          metrics);
  private final SubscriptionScenarioController controller =
      new SubscriptionScenarioController(manifest, validator, lifecycleManager);

  @Test
  void manifestIsValidAndSupportsPostprocess() {
    var body = controller.getManifest().getBody();

    assertThat(body).isNotNull();
    assertThat(body.getScenarioId()).isEqualTo("subscription");
    assertThat(body.getPostprocess().getSupported()).isTrue();
    try (var factory = Validation.buildDefaultValidatorFactory()) {
      assertThat(factory.getValidator().validate(body)).isEmpty();
    }
  }

  @Test
  void clearFaultsAnswersNoContentEvenWithoutAppliedFault() {
    assertThat(controller.clearScenarioFaults(UUID.randomUUID()).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(controller.applyScenarioFault(UUID.randomUUID(), null).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThatThrownBy(() -> new ScenarioManifest("/missing-manifest.json"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void validateSettingsDetectsCrossFieldErrors() {
    var invalid =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("intake", "direct-db"),
            Map.of(
                "normalRps", 500,
                "peakRps", 100,
                "surgeStartBeforeDeadlineSeconds", 60,
                "deadlineSeconds", 60),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));

    var result = controller.validateSettings(invalid).getBody();

    assertThat(result).isNotNull();
    assertThat(result.getValid()).isFalse();
    assertThat(result.getErrors()).hasSize(2);
  }

  @Test
  void preparePostprocessVerifyAndResetFlowSucceeds() throws InterruptedException {
    when(verificationQueryRepository.countSaved(any())).thenReturn(0L);
    when(verificationQueryRepository.countDuplicateUsers(any())).thenReturn(0L);
    when(verificationQueryRepository.countAfterDeadline(any(), any())).thenReturn(0L);
    when(verificationQueryRepository.sumRequestedQuantity(any())).thenReturn(0L);
    when(verificationQueryRepository.sumAllocatedShares(any())).thenReturn(0L);

    UUID runId = UUID.randomUUID();
    assertThat(controller.startPrepare(runId, validSettings()).getStatusCode())
        .isEqualTo(HttpStatus.ACCEPTED);

    awaitState(() -> controller.getPrepare(runId).getBody().getState(), TaskState.SUCCEEDED);

    assertThatThrownBy(() -> controller.startPrepare(UUID.randomUUID(), validSettings()))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));

    assertThat(controller.startPostprocess(runId).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    awaitState(() -> controller.getPostprocess(runId).getBody().getState(), TaskState.SUCCEEDED);

    assertThat(controller.startVerify(runId).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    awaitState(() -> controller.getVerify(runId).getBody().getState(), TaskState.SUCCEEDED);
    var verifyResult = controller.getVerify(runId).getBody().getResult();
    assertThat(verifyResult.getPassed()).isTrue();
    assertThat(verifyResult.getChecks()).hasSize(7);

    assertThat(controller.startReset(runId).getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    awaitState(() -> controller.getReset(runId).getBody().getState(), TaskState.SUCCEEDED);
  }

  @Test
  void startPrepareIsIdempotentForSameRunIdAndRejectsUnsupportedStrategy()
      throws InterruptedException {
    UUID runId = UUID.randomUUID();
    var first = controller.startPrepare(runId, validSettings()).getBody();
    awaitState(() -> controller.getPrepare(runId).getBody().getState(), TaskState.SUCCEEDED);

    var repeated = controller.startPrepare(runId, validSettings()).getBody();
    assertThat(repeated).isNotNull();
    assertThat(repeated.getRunId()).isEqualTo(first.getRunId());
    assertThat(repeated.getState()).isEqualTo(TaskState.SUCCEEDED);

    controller.startReset(runId);
    awaitState(() -> controller.getReset(runId).getBody().getState(), TaskState.SUCCEEDED);

    RunSettings badStrategy =
        new RunSettings(
            "2026-12-13.1",
            new StrategySelection("intake", "unsupported"),
            Map.of("totalShares", 1000, "maxSharesPerUser", 50, "deadlineSeconds", 60),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
    assertThatThrownBy(() -> controller.startPrepare(UUID.randomUUID(), badStrategy))
        .isInstanceOfSatisfying(
            ErrorResponseException.class,
            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST));
  }

  private static void awaitState(
      java.util.function.Supplier<TaskState> supplier, TaskState expected)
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

  private static RunSettings validSettings() {
    return new RunSettings(
        "2026-12-13.1",
        new StrategySelection("intake", "direct-db"),
        Map.of("totalShares", 1000, "maxSharesPerUser", 50, "deadlineSeconds", 60),
        new LoadSettings(LoadMode.FIXED_RATE, LoadShape.DEADLINE_SURGE, 10, 0, 10));
  }
}
