package lab.traffic.ticketing;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpClient;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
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
      "management.endpoints.web.exposure.include=health,prometheus"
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

  protected String management(String path) {
    return client(managementPort)
        .get()
        .uri(path)
        .exchange((req, res) -> new String(res.getBody().readAllBytes()));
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
