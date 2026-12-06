package lab.traffic.sample.load;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.UUID;
import lab.traffic.loadrunner.api.HttpMethod;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadResponse;
import lab.traffic.loadrunner.api.LoadScenario;
import lab.traffic.loadrunner.api.MeasuredHttpClient;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.RequestKind;
import lab.traffic.loadrunner.api.ResponseClassifier;
import lab.traffic.loadrunner.api.ScenarioRunContext;
import org.junit.jupiter.api.Test;

class SampleLoadScenarioTest {

    @Test
    void serviceLoaderFindsSampleScenarioAndExecutesGetHello() throws InterruptedException {
        var scenarios = ServiceLoader.load(LoadScenario.class).stream()
                .map(ServiceLoader.Provider::get)
                .filter(s -> "sample".equals(s.scenarioId()))
                .toList();

        assertEquals(1, scenarios.size());

        List<LoadRequest> captured = new ArrayList<>();
        List<Outcome> outcomes = new ArrayList<>();
        MeasuredHttpClient stubClient = (LoadRequest request, ResponseClassifier classifier) -> {
            captured.add(request);
            LoadResponse response = LoadResponse.of(200, Map.of(), "{\"greeting\":\"hi\"}");
            outcomes.add(classifier.classify(response));
            return response;
        };

        ScenarioRunContext context = new ScenarioRunContext() {
            private final UUID runId = UUID.randomUUID();

            @Override
            public UUID runId() {
                return runId;
            }

            @Override
            public String scenarioId() {
                return "sample";
            }

            @Override
            public String axisId() {
                return "greeting";
            }

            @Override
            public String strategyId() {
                return "hello";
            }

            @Override
            public Map<String, Object> settings() {
                return Map.of();
            }

            @Override
            public MeasuredHttpClient http() {
                return stubClient;
            }

            @Override
            public void recordMetric(String metricId, double value) {}

            @Override
            public void recordEvent(String eventId, Map<String, String> attributes) {}

            @Override
            public boolean isStopRequested() {
                return false;
            }
        };

        scenarios.getFirst().executeVirtualUser(context, 1L);

        assertEquals(1, captured.size());
        assertEquals(HttpMethod.GET, captured.getFirst().method());
        assertEquals("/sample/hello", captured.getFirst().path());
        assertEquals(RequestKind.PRIMARY, captured.getFirst().kind());
        assertTrue(outcomes.contains(Outcome.SUCCESS));
    }
}
