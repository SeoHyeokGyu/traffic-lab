package lab.traffic.experiment;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.function.Function;

/** instant query API 만 흉내 내는 테스트용 Prometheus. 받은 PromQL 을 순서대로 남긴다. */
final class FakePrometheus implements AutoCloseable {

  /** 결과가 없는 응답. 시계열이 없을 때와 같다. */
  static final String EMPTY = "";

  /** 500 응답. */
  static final String ERROR = "error";

  private final HttpServer server;
  private final List<String> queries = new CopyOnWriteArrayList<>();
  private volatile Function<String, String> answer = query -> EMPTY;
  private volatile long delayMillis;

  FakePrometheus() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/api/v1/query", this::handle);
    server.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
    server.start();
  }

  String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** PromQL 을 받아 값("12.5", "NaN")이나 {@link #EMPTY}, {@link #ERROR} 를 돌려준다. */
  FakePrometheus answer(Function<String, String> value) {
    answer = value;
    return this;
  }

  FakePrometheus delay(long millis) {
    delayMillis = millis;
    return this;
  }

  List<String> queries() {
    return List.copyOf(queries);
  }

  private void handle(HttpExchange exchange) throws IOException {
    String query =
        URLDecoder.decode(
            exchange.getRequestURI().getRawQuery().substring("query=".length()),
            StandardCharsets.UTF_8);
    queries.add(query);
    String value = answer.apply(query);
    try {
      Thread.sleep(delayMillis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
    String result = EMPTY.equals(value) ? "" : "{\"metric\":{},\"value\":[1,\"" + value + "\"]}";
    byte[] body =
        ("{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":["
                + result
                + "]}}")
            .getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(ERROR.equals(value) ? 500 : 200, body.length);
    exchange.getResponseBody().write(body);
    exchange.close();
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
