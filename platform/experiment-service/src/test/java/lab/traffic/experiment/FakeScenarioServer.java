package lab.traffic.experiment;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** 시나리오 대상 서비스와 load-runner 제어 API 를 흉내 내는 테스트용 HTTP 서버. 받은 요청을 순서대로 남긴다. */
final class FakeScenarioServer implements AutoCloseable {

  static final String TICKETING_MANIFEST =
      "../scenario-contract/src/main/openapi/examples/ticketing-manifest.json";
  static final String SUBSCRIPTION_MANIFEST =
      "../scenario-contract/src/main/openapi/examples/subscription-manifest.json";

  private final HttpServer server;
  private final List<String> requests = new CopyOnWriteArrayList<>();
  private final Map<String, Deque<String>> taskStates = new ConcurrentHashMap<>();
  private final Map<String, String> defaultTaskStates = new ConcurrentHashMap<>();
  private final Map<String, Long> delayMillis = new ConcurrentHashMap<>();
  private final Map<String, java.util.concurrent.ConcurrentLinkedDeque<Integer>> failures =
      new ConcurrentHashMap<>();
  private final AtomicBoolean endConditionMet = new AtomicBoolean(true);
  private final AtomicLong faultPutStatus = new AtomicLong(204);
  private final List<String> resetRunIds = new CopyOnWriteArrayList<>();
  private final AtomicReference<String> occupiedBy = new AtomicReference<>();
  private volatile boolean rejectPrepareUntilReset;
  private volatile int validateStatus = 200;
  private volatile String lastValidateRequest;
  private volatile String validateBody = "{\"valid\":true,\"errors\":[]}";
  private volatile Consumer<String> onRequest = r -> {};
  private volatile int manifestStatus = 200;
  private volatile Runnable onManifest = () -> {};

  FakeScenarioServer(String manifestPath) throws IOException {
    String manifestJson = manifestPath == null ? null : Files.readString(Path.of(manifestPath));
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/internal/scenario/manifest",
        exchange -> {
          onManifest.run();
          if (manifestStatus != 200) {
            respond(exchange, manifestStatus, "{}");
          } else if (manifestJson == null) {
            respond(exchange, 404, "{}");
          } else {
            respond(exchange, 200, manifestJson);
          }
        });
    server.createContext(
        "/internal/scenario/validate",
        exchange -> {
          record(exchange);
          lastValidateRequest =
              new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
          applyDelay(exchange.getRequestURI().getPath());
          // 검사를 기다리는 동안 생긴 일을 흉내 낼 수 있게 응답하기 전에 부른다.
          onRequest.accept("POST validate");
          respond(exchange, validateStatus, validateBody);
        });
    server.createContext("/internal/scenario/runs/", this::handleScenario);
    server.createContext(
        "/control/runs/",
        exchange -> {
          record(exchange);
          applyDelay(exchange.getRequestURI().getPath());
          respond(exchange, 202, "{\"running\":true}");
        });
    server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
    server.start();
  }

  String baseUrl() {
    return "http://127.0.0.1:" + port();
  }

  int port() {
    return server.getAddress().getPort();
  }

  /** GET {task} 가 돌려줄 상태를 차례로 정한다. 다 쓰면 마지막 값을 계속 돌려준다. */
  FakeScenarioServer taskStates(String task, String... states) {
    taskStates.put(task, new ArrayDeque<>(List.of(states)));
    defaultTaskStates.put(task, states[states.length - 1]);
    return this;
  }

  FakeScenarioServer endConditionMet(boolean value) {
    endConditionMet.set(value);
    return this;
  }

  FakeScenarioServer faultPutStatus(int status) {
    faultPutStatus.set(status);
    return this;
  }

  /** GET manifest 의 응답 코드. 200 이 아니면 manifest 를 주지 않는다. */
  FakeScenarioServer manifestStatus(int status) {
    manifestStatus = status;
    return this;
  }

  /** GET manifest 에 응답하기 전에 부른다. 여기서 기다리면 느린 대상을 흉내 낸다. */
  FakeScenarioServer onManifest(Runnable listener) {
    onManifest = listener;
    return this;
  }

  String lastValidateRequest() {
    return lastValidateRequest;
  }

  /** POST validate 의 응답. 정하지 않으면 200, valid=true 다. */
  FakeScenarioServer validateResponse(int status, String body) {
    validateStatus = status;
    validateBody = body;
    return this;
  }

  /** 경로 끝이 suffix 인 요청에 응답하기 전에 기다린다. */
  FakeScenarioServer delay(String suffix, long millis) {
    delayMillis.put(suffix, millis);
    return this;
  }

  /** "METHOD suffix" 요청에 다음 몇 번은 정한 상태 코드로 답한다(일시 오류). */
  FakeScenarioServer fail(String request, int... statuses) {
    var queue = new java.util.concurrent.ConcurrentLinkedDeque<Integer>();
    for (int status : statuses) {
      queue.add(status);
    }
    failures.put(request, queue);
    return this;
  }

  /** 5.1 처럼 앞 runId 의 POST reset 을 받기 전에는 다른 runId 의 POST prepare 에 409 로 답한다. */
  FakeScenarioServer rejectPrepareUntilReset() {
    rejectPrepareUntilReset = true;
    return this;
  }

  /** 이 runId 로 받은 POST reset 수. */
  long resetCount(UUID runId) {
    return resetRunIds.stream().filter(runId.toString()::equals).count();
  }

  FakeScenarioServer onRequest(Consumer<String> listener) {
    onRequest = listener;
    return this;
  }

  /** "METHOD /path/suffix" 형태(runId 는 뺀다)의 요청 기록. */
  List<String> requests() {
    return List.copyOf(requests);
  }

  boolean received(String request) {
    return requests.contains(request);
  }

  private void handleScenario(HttpExchange exchange) throws IOException {
    String request = record(exchange);
    String path = exchange.getRequestURI().getPath();
    String method = exchange.getRequestMethod();
    String task = path.substring(path.lastIndexOf('/') + 1);
    String runId = path.split("/")[4];
    applyDelay(path);
    var failing = failures.get(request);
    Integer failStatus = failing == null ? null : failing.pollFirst();
    if (failStatus != null) {
      respond(exchange, failStatus, "{}");
      return;
    }
    if ("POST reset".equals(request)) {
      resetRunIds.add(runId);
      occupiedBy.updateAndGet(current -> runId.equals(current) ? null : current);
    }
    if (rejectPrepareUntilReset
        && "POST prepare".equals(request)
        && !runId.equals(occupiedBy.updateAndGet(current -> current == null ? runId : current))) {
      respond(exchange, 409, "{}");
      return;
    }
    switch (task) {
      case "status" ->
          respond(
              exchange,
              200,
              "{\"runId\":\"" + runId + "\",\"endConditionMet\":" + endConditionMet.get() + "}");
      case "faults" -> {
        if ("PUT".equals(method)) {
          respondEmpty(exchange, (int) faultPutStatus.get());
        } else {
          respondEmpty(exchange, 204);
        }
      }
      case "prepare", "postprocess", "verify", "reset" -> {
        String state = "POST".equals(method) ? "RUNNING" : nextState(task);
        String result =
            "verify".equals(task) && "SUCCEEDED".equals(state)
                ? ",\"result\":{\"passed\":true,\"checks\":[],\"mismatches\":[],\"mismatchesTruncated\":false}"
                : "";
        respond(
            exchange,
            "POST".equals(method) ? 202 : 200,
            "{\"runId\":\""
                + runId
                + "\",\"state\":\""
                + state
                + "\""
                + ("FAILED".equals(state) ? ",\"message\":\"stub failure\"" : "")
                + result
                + "}");
      }
      default -> respond(exchange, 404, "{}");
    }
    onRequest.accept(request);
  }

  private void applyDelay(String path) {
    for (var entry : delayMillis.entrySet()) {
      if (path.endsWith(entry.getKey())) {
        try {
          Thread.sleep(entry.getValue());
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }

  private String nextState(String task) {
    Deque<String> states = taskStates.get(task);
    if (states != null) {
      synchronized (states) {
        if (states.size() > 1) {
          return states.poll();
        }
      }
    }
    return defaultTaskStates.getOrDefault(task, "SUCCEEDED");
  }

  private String record(HttpExchange exchange) {
    String path = exchange.getRequestURI().getPath();
    String suffix = path.substring(path.lastIndexOf('/') + 1);
    String request = exchange.getRequestMethod() + " " + suffix;
    requests.add(request);
    return request;
  }

  private static void respond(HttpExchange exchange, int status, String json) throws IOException {
    byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    exchange.getResponseBody().write(bytes);
    exchange.close();
  }

  private static void respondEmpty(HttpExchange exchange, int status) throws IOException {
    exchange.sendResponseHeaders(status, -1);
    exchange.close();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
