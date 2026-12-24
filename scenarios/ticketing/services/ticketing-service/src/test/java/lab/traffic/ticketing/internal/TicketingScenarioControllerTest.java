package lab.traffic.ticketing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/** DB 없이 답하는 계약 경로. 나머지는 RunLifecycleTest 가 실제 서비스로 본다. */
class TicketingScenarioControllerTest {

  private final TicketingScenarioController controller =
      new TicketingScenarioController(ScenarioManifest.manifest(), null);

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
  void errorRateFaultIsNotSupported() {
    assertThat(controller.applyScenarioFault(UUID.randomUUID(), null).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void postprocessIsNotSupported() {
    assertThat(controller.startPostprocess(UUID.randomUUID()).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(controller.getPostprocess(UUID.randomUUID()).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }
}
