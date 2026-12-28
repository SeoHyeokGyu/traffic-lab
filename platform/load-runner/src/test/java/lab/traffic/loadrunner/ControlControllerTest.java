package lab.traffic.loadrunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadShape;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class ControlControllerTest {

  @Test
  void delegatesStartStopAndStatusToLoadEngine() {
    LoadEngine loadEngine = mock(LoadEngine.class);
    ControlController controller = new ControlController(loadEngine);
    UUID runId = UUID.randomUUID();
    when(loadEngine.isRunning(runId)).thenReturn(true, false);

    var startRes =
        controller.start(
            runId,
            new LoadEngine.StartLoadRequest(
                null,
                "subscription",
                "intake",
                "direct-db",
                LoadMode.FIXED_RATE,
                LoadShape.DEADLINE_SURGE,
                10,
                0,
                0,
                5,
                0,
                Map.of()));
    assertThat(startRes.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
    assertThat(startRes.getBody()).containsEntry("runId", runId).containsEntry("running", true);
    verify(loadEngine).start(any());

    var statusRes = controller.status(runId);
    assertThat(statusRes.getBody()).containsEntry("running", true);

    var stopRes = controller.stop(runId);
    verify(loadEngine).stop(runId);
    assertThat(stopRes.getBody()).containsEntry("running", false);
  }
}
