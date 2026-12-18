package lab.traffic.ticketing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.Validation;
import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.VerificationCheckDefinition;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.ErrorResponseException;

class TicketingScenarioControllerTest {

  private final TicketingScenarioController controller = new TicketingScenarioController();

  @Test
  void manifestIsTheContractExampleAndValid() {
    var manifest = controller.getManifest().getBody();

    assertThat(manifest).isNotNull();
    assertThat(manifest.getScenarioId()).isEqualTo("ticketing");
    assertThat(manifest.getPostprocess().getSupported()).isFalse();
    try (var factory = Validation.buildDefaultValidatorFactory()) {
      assertThat(factory.getValidator().validate(manifest)).isEmpty();
    }
  }

  @Test
  void clearFaultsAnswersNoContentEvenWithoutAppliedFault() {
    assertThat(controller.clearScenarioFaults(UUID.randomUUID()).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
  }

  @Test
  void prepareIsIdempotentAndRejectsAnotherRun() {
    var runId = UUID.randomUUID();

    assertThat(controller.startPrepare(runId, settings()).getStatusCode())
        .isEqualTo(HttpStatus.ACCEPTED);
    assertThat(controller.startPrepare(runId, settings()).getBody().getState())
        .isEqualTo(TaskState.SUCCEEDED);
    assertThat(controller.getRunStatus(runId).getBody().getEndConditionMet()).isFalse();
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
        .isInstanceOf(ErrorResponseException.class);
    assertThat(controller.startPrepare(UUID.randomUUID(), settings()).getStatusCode())
        .isEqualTo(HttpStatus.ACCEPTED);
  }

  @Test
  void postprocessIsNotSupported() {
    assertThat(controller.startPostprocess(UUID.randomUUID()).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void verifyStubReportsEveryManifestCheckAsNotPassed() {
    var runId = UUID.randomUUID();
    controller.startPrepare(runId, settings());

    var status = controller.getVerify(runId).getBody();

    assertThat(status.getState()).isEqualTo(TaskState.SUCCEEDED);
    assertThat(status.getResult().getPassed()).isFalse();
    assertThat(status.getResult().getChecks())
        .extracting(check -> check.getId())
        .containsExactlyElementsOf(
            controller.getManifest().getBody().getVerificationChecks().stream()
                .map(VerificationCheckDefinition::getId)
                .toList());
    try (var factory = Validation.buildDefaultValidatorFactory()) {
      assertThat(factory.getValidator().validate(status)).isEmpty();
    }
  }

  private static RunSettings settings() {
    var load = new LoadSettings(LoadMode.FIXED_RATE, LoadShape.RAMP_HOLD, 10, 0, 10);
    return new RunSettings(
        "2026-12-05.2", new StrategySelection("entry", "no-queue"), Map.of(), load);
  }
}
