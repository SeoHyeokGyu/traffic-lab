package lab.traffic.delivery.load;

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

class DeliveryLoadScenarioTest {

  @Test
  void serviceLoaderFindsDeliveryScenario() {
    var scenarios =
        ServiceLoader.load(LoadScenario.class).stream()
            .map(ServiceLoader.Provider::get)
            .filter(s -> "delivery".equals(s.scenarioId()))
            .toList();

    assertEquals(1, scenarios.size());
  }

  @Test
  void alwaysSendsOrderWhenLookupRatioIsZero() throws InterruptedException {
    var captured = new ArrayList<LoadRequest>();
    var outcomes = new ArrayList<Outcome>();
    var context =
        contextWithSettings(Map.of("storeLookupRatioPercent", 0), captured, outcomes, 201);

    new DeliveryLoadScenario().executeVirtualUser(context, 1L);

    assertEquals(1, captured.size());
    assertEquals(HttpMethod.POST, captured.getFirst().method());
    assertEquals("/delivery/orders", captured.getFirst().path());
    assertEquals(RequestKind.PRIMARY, captured.getFirst().kind());
    assertTrue(outcomes.contains(Outcome.SUCCESS));
  }

  @Test
  void orderResponse503IsRejectedNotFailure() throws InterruptedException {
    var captured = new ArrayList<LoadRequest>();
    var outcomes = new ArrayList<Outcome>();
    var context =
        contextWithSettings(Map.of("storeLookupRatioPercent", 0), captured, outcomes, 503);

    new DeliveryLoadScenario().executeVirtualUser(context, 1L);

    assertEquals(List.of(Outcome.REJECTED), outcomes);
  }

  @Test
  void alwaysSendsStoreLookupWhenLookupRatioIsHundred() throws InterruptedException {
    var captured = new ArrayList<LoadRequest>();
    var outcomes = new ArrayList<Outcome>();
    var context =
        contextWithSettings(
            Map.of("storeLookupRatioPercent", 100, "storeCount", 10), captured, outcomes, 200);

    new DeliveryLoadScenario().executeVirtualUser(context, 1L);

    assertEquals(1, captured.size());
    assertEquals(HttpMethod.GET, captured.getFirst().method());
    assertTrue(captured.getFirst().path().startsWith("/delivery/stores/s-0"));
    assertEquals(RequestKind.AUXILIARY, captured.getFirst().kind());
  }

  private static ScenarioRunContext contextWithSettings(
      Map<String, Object> settings,
      List<LoadRequest> captured,
      List<Outcome> outcomes,
      int statusCode) {
    MeasuredHttpClient stubClient =
        (LoadRequest request, ResponseClassifier classifier) -> {
          captured.add(request);
          var response = LoadResponse.of(statusCode, Map.of(), "{}");
          outcomes.add(classifier.classify(response));
          return response;
        };

    return new ScenarioRunContext() {
      private final UUID runId = UUID.randomUUID();

      @Override
      public UUID runId() {
        return runId;
      }

      @Override
      public String scenarioId() {
        return "delivery";
      }

      @Override
      public String axisId() {
        return "payment-protection";
      }

      @Override
      public String strategyId() {
        return "timeout-only";
      }

      @Override
      public Map<String, Object> settings() {
        return settings;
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
  }
}
