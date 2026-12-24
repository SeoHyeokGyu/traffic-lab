package lab.traffic.ticketing.load;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadResponse;
import lab.traffic.loadrunner.api.MeasuredHttpClient;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.ScenarioRunContext;

/** 요청과 분류, 지표를 적어 두는 실행 컨텍스트. */
final class FakeRun implements ScenarioRunContext {

  static final String HOLD_ID = "8b6e2c1a-0b5e-4c53-9d1f-5e0f6f1f2a3b";

  final UUID runId = UUID.randomUUID();
  final List<LoadRequest> requests = Collections.synchronizedList(new ArrayList<>());
  final List<Outcome> outcomes = Collections.synchronizedList(new ArrayList<>());
  final Map<String, Object> settings =
      new HashMap<>(
          Map.of("paymentDelayMinMillis", 0, "paymentDelayMaxMillis", 0, "unpaidRatio", 0));
  volatile boolean stopRequested;

  Function<LoadRequest, LoadResponse> onHold = request -> held();
  volatile LoadResponse paymentResponse = response(200, "{}");

  private final Map<String, Double> metrics = new ConcurrentHashMap<>();

  static LoadResponse held() {
    return response(201, "{\"holdId\":\"" + HOLD_ID + "\",\"seatId\":\"A-1\"}");
  }

  static LoadResponse refused(String code) {
    return response(409, "{\"code\":\"" + code + "\"}");
  }

  static LoadResponse response(int status, String body) {
    return LoadResponse.of(status, Map.of(), body);
  }

  List<LoadRequest> holds() {
    return requests.stream().filter(r -> r.path().endsWith("/hold")).toList();
  }

  List<LoadRequest> payments() {
    return requests.stream().filter(r -> r.path().endsWith("/payment")).toList();
  }

  Double lastMetric(String id) {
    return metrics.get(id);
  }

  @Override
  public MeasuredHttpClient http() {
    return (request, classifier) -> {
      requests.add(request);
      LoadResponse response =
          request.path().endsWith("/hold") ? onHold.apply(request) : paymentResponse;
      outcomes.add(classifier.classify(response));
      return response;
    };
  }

  @Override
  public UUID runId() {
    return runId;
  }

  @Override
  public String scenarioId() {
    return "ticketing";
  }

  @Override
  public String axisId() {
    return "seat-hold";
  }

  @Override
  public String strategyId() {
    return "no-lock";
  }

  @Override
  public Map<String, Object> settings() {
    return settings;
  }

  @Override
  public void recordMetric(String metricId, double value) {
    metrics.put(metricId, value);
  }

  @Override
  public void recordEvent(String eventId, Map<String, String> attributes) {}

  @Override
  public boolean isStopRequested() {
    return stopRequested;
  }
}
