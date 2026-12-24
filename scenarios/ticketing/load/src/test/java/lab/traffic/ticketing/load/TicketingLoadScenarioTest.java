package lab.traffic.ticketing.load;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.ServiceLoader;
import java.util.stream.IntStream;
import lab.traffic.loadrunner.api.HttpMethod;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadResponse;
import lab.traffic.loadrunner.api.LoadScenario;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.RequestKind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

@Timeout(20)
class TicketingLoadScenarioTest {

  private final TicketingLoadScenario scenario = new TicketingLoadScenario();
  private final FakeRun run = new FakeRun();

  @Test
  void isFoundByServiceLoader() {
    assertThat(ServiceLoader.load(LoadScenario.class))
        .singleElement()
        .isInstanceOf(TicketingLoadScenario.class);
    assertThat(scenario.scenarioId()).isEqualTo("ticketing");
  }

  @Test
  void holdsASeatThenPays() throws InterruptedException {
    scenario.executeVirtualUser(run, 31);

    LoadRequest hold = run.requests.get(0);
    assertThat(hold.method()).isEqualTo(HttpMethod.POST);
    assertThat(hold.path()).matches("/ticketing/seats/[A-Z]+-\\d+/hold");
    assertThat(hold.kind()).isEqualTo(RequestKind.PRIMARY);
    assertThat(hold.headers()).containsEntry("X-Run-Id", run.runId.toString());
    assertThat(hold.body()).isEqualTo("{\"userId\":\"u-31\"}");
    LoadRequest payment = run.requests.get(1);
    assertThat(payment.path()).isEqualTo("/ticketing/holds/" + FakeRun.HOLD_ID + "/payment");
    assertThat(payment.kind()).isEqualTo(RequestKind.AUXILIARY);
    assertThat(payment.headers()).containsEntry("X-Run-Id", run.runId.toString());
    assertThat(run.requests).hasSize(2);
    assertThat(run.lastMetric("holdSuccessRate")).isEqualTo(1.0);
    assertThat(run.lastMetric("paymentP99")).isNotNegative();
  }

  @ParameterizedTest
  @ValueSource(strings = {"SEAT_TAKEN", "LOCK_TIMEOUT", "RETRY_EXHAUSTED"})
  void picksAnotherSeatUpToTheLimit(String code) throws InterruptedException {
    run.settings.put("reselectLimit", 3);
    run.onHold = request -> FakeRun.refused(code);

    scenario.executeVirtualUser(run, 1);

    assertThat(run.holds()).hasSize(4).extracting(LoadRequest::path).doesNotHaveDuplicates();
    assertThat(run.payments()).isEmpty();
  }

  @Test
  void paysForTheSeatItGotAfterReselecting() throws InterruptedException {
    run.onHold = request -> run.holds().size() < 3 ? FakeRun.refused("SEAT_TAKEN") : FakeRun.held();

    scenario.executeVirtualUser(run, 1);

    assertThat(run.holds()).hasSize(3);
    assertThat(run.payments()).hasSize(1);
    assertThat(run.lastMetric("holdSuccessRate")).isEqualTo(1.0 / 3);
  }

  @Test
  void soldOutAndFailuresEndTheUser() throws InterruptedException {
    for (LoadResponse response :
        new LoadResponse[] {
          FakeRun.refused("SOLD_OUT"),
          FakeRun.response(503, ""),
          LoadResponse.transportFailure(new IOException("timeout")),
          FakeRun.response(429, null)
        }) {
      FakeRun each = new FakeRun();
      each.onHold = request -> response;

      scenario.executeVirtualUser(each, 1);

      assertThat(each.requests).hasSize(1);
    }
  }

  @Test
  void unpaidRatioDecidesWhoAbandonsTheSeat() throws InterruptedException {
    run.settings.put("unpaidRatio", 20);
    for (int i = 0; i < 5_000; i++) {
      scenario.executeVirtualUser(run, i);
    }

    assertThat(run.payments().size() / 5_000.0).isBetween(0.77, 0.83);
  }

  @ParameterizedTest
  @CsvSource({
    "201, , SUCCESS",
    "409, SEAT_TAKEN, REJECTED",
    "409, SOLD_OUT, REJECTED",
    "403, ADMISSION_REQUIRED, REJECTED",
    "429, , REJECTED",
    "409, LOCK_TIMEOUT, CONTENTION",
    "409, RETRY_EXHAUSTED, CONTENTION",
    "400, RUN_ID_REQUIRED, FAILURE",
    "409, RUN_NOT_ACTIVE, FAILURE",
    "409, , FAILURE",
    "404, SEAT_NOT_FOUND, FAILURE",
    "500, , FAILURE",
    "503, , FAILURE"
  })
  void classifiesByCode(int status, String code, Outcome expected) throws InterruptedException {
    run.settings.put("reselectLimit", 0);
    run.onHold =
        request ->
            FakeRun.response(
                status, code == null ? "<html>" : "{\"message\":\"m\",\"code\":\"" + code + "\"}");

    scenario.executeVirtualUser(run, 1);

    assertThat(run.outcomes.getFirst()).isEqualTo(expected);
  }

  @Test
  void transportErrorIsAFailure() {
    assertThat(
            TicketingLoadScenario.classifyHold(
                LoadResponse.transportFailure(new IOException("reset"))))
        .isEqualTo(Outcome.FAILURE);
  }

  @Test
  void stopDuringThePaymentDelayEndsTheUserWithoutPaying() throws InterruptedException {
    run.settings.putAll(Map.of("paymentDelayMinMillis", 60_000, "paymentDelayMaxMillis", 60_000));
    Thread user = startUser(run);
    awaitDelay(user);

    run.stopRequested = true;

    assertThat(user.join(Duration.ofSeconds(1))).isTrue();
    assertThat(run.payments()).isEmpty();
  }

  @Test
  void interruptDuringThePaymentDelayEndsTheUser() throws InterruptedException {
    run.settings.putAll(Map.of("paymentDelayMinMillis", 60_000, "paymentDelayMaxMillis", 60_000));
    Thread user = startUser(run);
    awaitDelay(user);

    user.interrupt();

    assertThat(user.join(Duration.ofSeconds(1))).isTrue();
    assertThat(run.payments()).isEmpty();
  }

  /** 호출기는 인터럽트를 전송 실패로 돌려주고 표시를 남긴다. */
  @Test
  void requestCutByStopIsNotCountedInTheMetric() {
    run.onHold =
        request -> {
          Thread.currentThread().interrupt();
          return LoadResponse.transportFailure(new InterruptedException());
        };

    assertThatThrownBy(() -> scenario.executeVirtualUser(run, 1))
        .isInstanceOf(InterruptedException.class);
    assertThat(run.lastMetric("holdSuccessRate")).isNull();
  }

  @ParameterizedTest
  @CsvSource({"409, HOLD_EXPIRED", "503, ", "409, RUN_NOT_ACTIVE"})
  void paymentsThatDidNotSucceedAreLeftOutOfP99(int status, String code)
      throws InterruptedException {
    run.paymentResponse =
        FakeRun.response(status, code == null ? "" : "{\"code\":\"" + code + "\"}");

    scenario.executeVirtualUser(run, 1);

    assertThat(run.payments()).hasSize(1);
    assertThat(run.lastMetric("paymentP99")).isNull();
  }

  @Test
  void sendsNothingAfterStop() throws InterruptedException {
    run.stopRequested = true;

    scenario.executeVirtualUser(run, 1);

    assertThat(run.requests).isEmpty();
  }

  @Test
  void runsDoNotShareMetrics() throws InterruptedException {
    FakeRun failing = new FakeRun();
    failing.onHold = request -> FakeRun.refused("SOLD_OUT");

    IntStream.range(0, 10).forEach(i -> execute(failing));
    scenario.executeVirtualUser(run, 1);

    assertThat(run.lastMetric("holdSuccessRate")).isEqualTo(1.0);
    assertThat(failing.lastMetric("holdSuccessRate")).isZero();
  }

  @Test
  void defaultsAreThoseOfTheManifest() {
    var manifest =
        JsonMapper.builder().build().readTree(new File(System.getProperty("ticketing.manifest")));
    Map<String, Object> defaults = new HashMap<>();
    for (var setting : manifest.get("settings")) {
      var value = setting.get("defaultValue");
      if (value != null) {
        defaults.put(
            setting.get("id").asString(), value.isNumber() ? value.asInt() : value.asString());
      }
    }

    assertThat(LoadPlan.from(Map.of())).isEqualTo(LoadPlan.from(defaults));
    // 값이 null 인 설정은 대상 서비스와 같이 비운 것으로 본다.
    Map<String, Object> nulls = new HashMap<>();
    defaults.keySet().forEach(id -> nulls.put(id, null));
    assertThat(LoadPlan.from(nulls)).isEqualTo(LoadPlan.from(defaults));
    assertThat(defaults)
        .containsKeys(
            "seatCount",
            "seatDistribution",
            "paymentDelayMinMillis",
            "paymentDelayMaxMillis",
            "reselectLimit",
            "unpaidRatio");
  }

  private Thread startUser(FakeRun context) {
    return Thread.ofVirtual().start(() -> execute(context));
  }

  private void execute(FakeRun context) {
    try {
      scenario.executeVirtualUser(context, 1);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }

  /** 요청은 가짜라 바로 끝난다. 시간을 정해 기다리는 곳은 결제 전 대기뿐이다. */
  private void awaitDelay(Thread user) throws InterruptedException {
    while (user.getState() != Thread.State.TIMED_WAITING) {
      Thread.sleep(5);
    }
    assertThat(run.holds()).hasSize(1);
  }
}
