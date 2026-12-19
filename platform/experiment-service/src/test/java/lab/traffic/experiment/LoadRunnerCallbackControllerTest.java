package lab.traffic.experiment;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class LoadRunnerCallbackControllerTest {

  private final ExperimentOrchestrator orchestrator = mock(ExperimentOrchestrator.class);
  private final MockMvc mvc =
      MockMvcBuilders.standaloneSetup(new LoadRunnerCallbackController(orchestrator)).build();

  @Test
  void rejectsMetricSampleMissingRequiredFields() throws Exception {
    UUID runId = UUID.randomUUID();

    mvc.perform(
            post("/internal/load-runner/runs/{runId}/metrics", runId)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"second\":1}"))
        .andExpect(status().isBadRequest());

    verify(orchestrator, never()).acceptLoadRunnerMetrics(eq(runId), any());
  }

  @Test
  void acceptsCompleteMetricSample() throws Exception {
    UUID runId = UUID.randomUUID();
    String body =
        """
        {"runId":"%s","second":1,"phase":"HOLD","faultActive":false,
         "outcomes":{"success":10,"rejected":0,"contention":0,"failure":0},
         "tps":10.0,"successTps":10.0,"latencyMillis":{"p50":5.0,"p95":6.0,"p99":7.0},
         "errorRate":0.0,"rejectionRate":0.0,"contentionRate":0.0,
         "activeVirtualUsers":10,"scenario":{}}
        """
            .formatted(runId);

    mvc.perform(
            post("/internal/load-runner/runs/{runId}/metrics", runId)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body))
        .andExpect(status().isOk());

    verify(orchestrator).acceptLoadRunnerMetrics(eq(runId), any());
  }
}
