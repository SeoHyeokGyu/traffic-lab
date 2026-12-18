package lab.traffic.sample;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class SampleScenarioControllerTest {

  private final SampleScenarioController controller = new SampleScenarioController();

  @Test
  void manifestDeclaresCurrentContractVersion() {
    assertThat(controller.getManifest().getBody().getContractVersion()).isEqualTo("0.2");
  }

  @Test
  void clearFaultsAnswersNoContentEvenWithoutAppliedFault() {
    assertThat(controller.clearScenarioFaults(UUID.randomUUID()).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
  }
}
