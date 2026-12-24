package lab.traffic.ticketing;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.MeterRegistry;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Collectors;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.StrategySelection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestClient;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 서비스를 실제 PostgreSQL 에 붙여 HTTP 로 부르는 테스트의 바탕. 컨테이너와 컨텍스트는 테스트 클래스끼리 같이 쓴다. */
@EnabledIf("lab.traffic.ticketing.DockerCheck#enabled")
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      // application.yml 의 Config Server import 는 필수라 optional 로 바꿔야 Config Server 없이 뜬다.
      "CONFIG_SERVER_IMPORT=optional:configserver:",
      "spring.cloud.config.enabled=false",
      "eureka.client.enabled=false",
      "management.server.port=0",
      "management.endpoints.web.exposure.include=health,prometheus",
      // Prometheus 레지스트리는 지표 등록 실패를 JVM 마다 한 번만 WARN 으로 알리고 그 뒤에는 DEBUG 로 남긴다.
      "logging.level.io.micrometer.prometheusmetrics=DEBUG"
    })
public abstract class TicketingServiceTestBase {

  /** 상한을 일부러 작게 둔다. dbPoolSize 를 채우지 못하는 경우를 본다. */
  protected static final int MAX_CONNECTIONS = 60;

  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer("postgres:18.7-alpine")
          .withCommand("postgres", "-c", "fsync=off", "-c", "max_connections=" + MAX_CONNECTIONS);

  private static final HttpClient HTTP =
      HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

  @Autowired protected JdbcClient jdbc;
  @Autowired private MeterRegistry meterRegistry;
  @LocalServerPort private int port;
  @LocalManagementPort private int managementPort;

  @DynamicPropertySource
  static void dataSource(DynamicPropertyRegistry registry) {
    POSTGRES.start();
    registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
    registry.add("spring.datasource.username", POSTGRES::getUsername);
    registry.add("spring.datasource.password", POSTGRES::getPassword);
  }

  private UUID startedRun;

  @AfterEach
  void resetStartedRun() {
    if (startedRun != null) {
      reset(startedRun);
      startedRun = null;
    }
  }

  /** 서비스 풀을 거치지 않는 별도 연결. 락을 잡아 두 트랜잭션의 순서를 맞출 때 쓴다. */
  protected static Connection openConnection() throws SQLException {
    return DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
  }

  /**
   * 클래스패스에서 고르게 두면 Apache HttpClient 가 잡힌다. 그쪽은 한 주소에 연결을 5개만 열어 경합을 만들지 못하고, 503 을 몰래 다시 보내 풀 고갈을
   * 가린다.
   */
  private static RestClient client(int port) {
    return RestClient.builder()
        .requestFactory(new JdkClientHttpRequestFactory(HTTP))
        .baseUrl("http://127.0.0.1:" + port)
        .build();
  }

  protected record Response(HttpStatusCode status, Map<String, Object> body) {

    public int code() {
      return status.value();
    }
  }

  @SuppressWarnings("unchecked")
  protected Response exchange(Function<RestClient, RestClient.RequestHeadersSpec<?>> request) {
    return request
        .apply(client(port))
        .exchange(
            (req, res) -> {
              Map<String, Object> body = null;
              if (res.getHeaders().getContentType() != null) {
                body = res.bodyTo(Map.class);
              }
              return new Response(res.getStatusCode(), body);
            });
  }

  protected Response post(UUID runId, String task, Object body) {
    return exchange(
        client -> {
          var spec = client.post().uri("/internal/scenario/runs/{id}/{task}", runId, task);
          return body == null ? spec : spec.body(body);
        });
  }

  protected Response get(UUID runId, String task) {
    return exchange(client -> client.get().uri("/internal/scenario/runs/{id}/{task}", runId, task));
  }

  protected Response hold(UUID runId, String seatId, String userId) {
    return exchange(
        client ->
            client
                .post()
                .uri("/seats/{seatId}/hold", seatId)
                .header("X-Run-Id", runId.toString())
                .body(Map.of("userId", userId)));
  }

  protected Response pay(UUID runId, Object holdId) {
    return exchange(
        client ->
            client
                .post()
                .uri("/holds/{holdId}/payment", holdId)
                .header("X-Run-Id", runId.toString()));
  }

  /** verify 를 끝까지 돌리고 검증식 ID 별 결과를 돌려준다. */
  @SuppressWarnings("unchecked")
  protected Verification verify(UUID runId) {
    assertThat(post(runId, "verify", null).code()).isEqualTo(202);
    Map<String, Object> status = awaitTask(runId, "verify");
    assertThat(status).as("verify: %s", status).containsEntry("state", "SUCCEEDED");
    Map<String, Object> result = (Map<String, Object>) status.get("result");
    Map<String, Integer> mismatches = new HashMap<>();
    for (var check : (List<Map<String, Object>>) result.get("checks")) {
      int count = (int) check.get("mismatchCount");
      assertThat(check.get("passed")).isEqualTo(count == 0);
      mismatches.put((String) check.get("id"), count);
    }
    return new Verification(
        (boolean) result.get("passed"),
        mismatches,
        (List<Map<String, String>>) result.get("mismatches"),
        (boolean) result.get("mismatchesTruncated"));
  }

  protected record Verification(
      boolean passed,
      Map<String, Integer> mismatchCounts,
      List<Map<String, String>> samples,
      boolean truncated) {}

  /** 좌석 행을 잡아 그 좌석을 바꾸려는 트랜잭션을 멈춰 세운다. 연결을 닫으면 풀린다. */
  protected static Connection lockSeat(UUID runId, String seatId) throws SQLException {
    Connection connection = openConnection();
    connection.setAutoCommit(false);
    try (var statement =
        connection.prepareStatement(
            "SELECT 1 FROM seat WHERE run_id = ? AND seat_id = ? FOR UPDATE")) {
      statement.setObject(1, runId);
      statement.setString(2, seatId);
      assertThat(statement.executeQuery().next()).isTrue();
    }
    return connection;
  }

  /** 락을 기다리는 서비스 쪽 연결 수. */
  protected long waitingForLock() {
    return jdbc.sql(
            """
            SELECT count(*) FROM pg_stat_activity
            WHERE wait_event_type = 'Lock' AND datname = current_database()
            """)
        .query(Long.class)
        .single();
  }

  /** 이 실험의 run_id 가 붙은 지표 값. 없으면 실패한다. */
  protected double metric(String name, UUID runId) {
    String scrape = management("/actuator/prometheus");
    return scrape
        .lines()
        .filter(line -> line.startsWith(name + "{") && line.contains("run_id=\"" + runId + "\""))
        .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
        .findFirst()
        .orElseThrow(() -> missingMetric(name, runId, scrape));
  }

  /** 등록되지 않은 것인지, 등록됐는데 출력에서 빠진 것인지 가릴 수 있게 양쪽을 모두 남긴다. */
  private AssertionError missingMetric(String name, UUID runId, String scrape) {
    String registered =
        meterRegistry.getMeters().stream()
            .map(meter -> meter.getId().toString())
            .filter(id -> id.contains("ticketing."))
            .collect(Collectors.joining("\n"));
    System.out.printf(
        "지표 %s 가 없다. run_id %s, 관리 포트 %d%n--- 등록된 지표%n%s%n--- 스크레이프 전문%n%s%n",
        name, runId, managementPort, registered, scrape);
    String exposed =
        scrape.lines().filter(l -> l.startsWith("ticketing_")).collect(Collectors.joining("\n"));
    return new AssertionError(
        "지표가 없다: %s, run_id %s%n--- 등록된 지표%n%s%n--- 출력된 지표%n%s"
            .formatted(name, runId, registered, exposed));
  }

  /** 오류 응답을 본문으로 착각하지 않게 200 만 받는다. */
  protected String management(String path) {
    return client(managementPort)
        .get()
        .uri(path)
        .exchange(
            (req, res) -> {
              String body = new String(res.getBody().readAllBytes(), StandardCharsets.UTF_8);
              assertThat(res.getStatusCode().value())
                  .as("%s, 관리 포트 %d, %s%n%s", path, managementPort, res.getHeaders(), body)
                  .isEqualTo(200);
              return body;
            });
  }

  /** PostgreSQL 이 지금까지 교착을 발견한 횟수. 통계 뷰와 달리 늦게 반영되지 않는다. */
  protected static long deadlocksInServerLog() {
    return POSTGRES.getLogs().lines().filter(l -> l.contains("deadlock detected")).count();
  }

  /** prepare 를 보낸다. 테스트가 끝나면 reset 한다. */
  protected Response startPrepare(UUID runId, RunSettings settings) {
    Response response = post(runId, "prepare", settings);
    if (response.code() == 202) {
      startedRun = runId;
    }
    return response;
  }

  protected UUID prepare(RunSettings settings) {
    UUID runId = UUID.randomUUID();
    Response started = startPrepare(runId, settings);
    assertThat(started.code()).as("prepare: %s", started.body()).isEqualTo(202);
    Map<String, Object> status = awaitTask(runId, "prepare");
    assertThat(status).containsEntry("state", "SUCCEEDED");
    return runId;
  }

  protected void reset(UUID runId) {
    assertThat(post(runId, "reset", null).code()).isEqualTo(202);
    assertThat(awaitTask(runId, "reset")).containsEntry("state", "SUCCEEDED");
  }

  protected Map<String, Object> awaitTask(UUID runId, String task) {
    Map<String, Object>[] last = new Map[1];
    await(
        task + " 완료",
        () -> {
          last[0] = get(runId, task).body();
          return !"RUNNING".equals(last[0].get("state"));
        });
    return last[0];
  }

  protected static void await(String what, BooleanSupplier condition) {
    long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("30초 안에 끝나지 않았다: " + what);
      }
      sleep(10);
    }
  }

  protected static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  protected long count(String table, UUID runId) {
    return jdbc.sql("SELECT count(*) FROM " + table + " WHERE run_id = ?")
        .param(runId)
        .query(Long.class)
        .single();
  }

  protected long count(String table, UUID runId, String status) {
    return jdbc.sql("SELECT count(*) FROM " + table + " WHERE run_id = ? AND status = ?")
        .params(runId, status)
        .query(Long.class)
        .single();
  }

  protected static RunSettings settings(String strategyId, Map<String, Object> overrides) {
    Map<String, Object> values = new HashMap<>(Map.of("seatCount", 30, "holdSeconds", 20));
    values.putAll(overrides);
    String axisId = strategyId.equals("no-queue") ? "entry" : "seat-hold";
    return new RunSettings(
        "2026-12-05.2",
        new StrategySelection(axisId, strategyId),
        values,
        new LoadSettings(LoadMode.FIXED_USERS, LoadShape.RAMP_HOLD, 1_000_000, 0, 60));
  }
}
