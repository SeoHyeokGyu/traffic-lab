package lab.traffic.subscription.load;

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

class SubscriptionLoadScenarioTest {

  @Test
  void serviceLoaderFindsSubscriptionScenarioAndClassifiesResponses() throws InterruptedException {
    var scenarios =
        ServiceLoader.load(LoadScenario.class).stream()
            .map(ServiceLoader.Provider::get)
            .filter(s -> "subscription".equals(s.scenarioId()))
            .toList();

    assertEquals(1, scenarios.size());

    List<LoadRequest> captured = new ArrayList<>();
    List<Outcome> outcomes = new ArrayList<>();
    MeasuredHttpClient stubClient =
        (LoadRequest request, ResponseClassifier classifier) -> {
          captured.add(request);
          outcomes.add(
              classifier.classify(LoadResponse.transportFailure(new RuntimeException("io"))));
          outcomes.add(
              classifier.classify(LoadResponse.of(200, Map.of(), "{\"status\":\"ACCEPTED\"}")));
          outcomes.add(
              classifier.classify(LoadResponse.of(299, Map.of(), "{\"status\":\"ACCEPTED\"}")));
          outcomes.add(classifier.classify(LoadResponse.of(199, Map.of(), "")));
          outcomes.add(classifier.classify(LoadResponse.of(302, Map.of(), "")));
          outcomes.add(
              classifier.classify(LoadResponse.of(400, Map.of(), "{\"status\":\"REJECTED\"}")));
          outcomes.add(
              classifier.classify(LoadResponse.of(409, Map.of(), "{\"status\":\"REJECTED\"}")));
          outcomes.add(classifier.classify(LoadResponse.of(499, Map.of(), "")));
          outcomes.add(classifier.classify(LoadResponse.of(500, Map.of(), "")));
          return LoadResponse.of(201, Map.of(), "{\"status\":\"ACCEPTED\"}");
        };

    scenarios
        .getFirst()
        .executeVirtualUser(contextWith(stubClient, Map.of("maxSharesPerUser", 10), false), 42L);

    assertEquals(1, captured.size());
    LoadRequest request = captured.getFirst();
    assertEquals(HttpMethod.POST, request.method());
    assertEquals("/subscription/subscriptions", request.path());
    assertEquals(RequestKind.PRIMARY, request.kind());
    assertTrue(request.body().contains("\"quantity\":3"));
    assertEquals(
        List.of(
            Outcome.FAILURE,
            Outcome.SUCCESS,
            Outcome.SUCCESS,
            Outcome.FAILURE,
            Outcome.FAILURE,
            Outcome.REJECTED,
            Outcome.REJECTED,
            Outcome.REJECTED,
            Outcome.FAILURE),
        outcomes);

    captured.clear();
    scenarios.getFirst().executeVirtualUser(contextWith(stubClient, null, true), 1L);
    assertEquals(0, captured.size());

    scenarios.getFirst().executeVirtualUser(contextWith(stubClient, null, false), 1L);
    scenarios
        .getFirst()
        .executeVirtualUser(contextWith(stubClient, Map.of("maxSharesPerUser", "20"), false), 1L);
    scenarios
        .getFirst()
        .executeVirtualUser(contextWith(stubClient, Map.of("maxSharesPerUser", "  "), false), 1L);
    scenarios
        .getFirst()
        .executeVirtualUser(contextWith(stubClient, Map.of("maxSharesPerUser", "abc"), false), 1L);
    scenarios
        .getFirst()
        .executeVirtualUser(
            contextWith(stubClient, Map.of("maxSharesPerUser", new Object()), false), 1L);
    assertEquals(5, captured.size());
  }

  private static ScenarioRunContext contextWith(
      MeasuredHttpClient client, Map<String, Object> settings, boolean stopRequested) {
    return new ScenarioRunContext() {
      private final UUID runId = UUID.randomUUID();

      @Override
      public UUID runId() {
        return runId;
      }

      @Override
      public String scenarioId() {
        return "subscription";
      }

      @Override
      public String axisId() {
        return "intake";
      }

      @Override
      public String strategyId() {
        return "direct-db";
      }

      @Override
      public Map<String, Object> settings() {
        return settings;
      }

      @Override
      public MeasuredHttpClient http() {
        return client;
      }

      @Override
      public void recordMetric(String metricId, double value) {}

      @Override
      public void recordEvent(String eventId, Map<String, String> attributes) {}

      @Override
      public boolean isStopRequested() {
        return stopRequested;
      }
    };
  }
}
