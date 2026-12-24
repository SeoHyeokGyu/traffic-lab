package lab.traffic.ticketing.load;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lab.traffic.loadrunner.api.HttpMethod;
import lab.traffic.loadrunner.api.LoadRequest;
import lab.traffic.loadrunner.api.LoadResponse;
import lab.traffic.loadrunner.api.LoadScenario;
import lab.traffic.loadrunner.api.Outcome;
import lab.traffic.loadrunner.api.RequestKind;
import lab.traffic.loadrunner.api.ScenarioRunContext;

/**
 * 5.1 좌석 예매의 가상 사용자. 한 명이 한 사람이고 한 좌석만 산다: 좌석을 골라 점유하고, 결제 시간을 기다렸다가 결제하거나 결제하지 않고 떠난다.
 *
 * <p>점유하지 못했을 때
 *
 * <ul>
 *   <li>{@code SEAT_TAKEN}, {@code LOCK_TIMEOUT}, {@code RETRY_EXHAUSTED}: 다른 좌석을 고른다. {@code
 *       reselectLimit} 번까지다. 명세가 "좌석을 점유하지 못한 가상 사용자는 다른 좌석을 다시 고른다"고 적는다.
 *   <li>{@code SOLD_OUT}: 바로 끝낸다.
 *   <li>실패(5xx, 타임아웃, 연결 실패): 끝낸다. 응답만 못 받고 점유는 됐을 수 있어 다시 고르면 한 사람이 두 좌석을 잡는다.
 *   <li>그 밖의 거절(429, 입장 토큰 없음): 끝낸다.
 * </ul>
 */
public final class TicketingLoadScenario implements LoadScenario {

  /** load-runner 는 중단할 때 스레드를 인터럽트하므로 대개는 이 간격을 기다리지 않는다. */
  private static final long STOP_CHECK_MILLIS = 250;

  private static final Pattern CODE = Pattern.compile("\"code\"\\s*:\\s*\"([A-Z_]+)\"");
  private static final Pattern HOLD_ID = Pattern.compile("\"holdId\"\\s*:\\s*\"([0-9a-f-]+)\"");

  /** 이 객체는 모든 실험이 같이 쓰고, 실험이 끝났다는 신호는 없다. 컨텍스트를 약한 키로 두어 load-runner 가 실험을 놓으면 같이 사라지게 한다. */
  private final Map<ScenarioRunContext, RunMetrics> metricsByRun = new WeakHashMap<>();

  @Override
  public String scenarioId() {
    return "ticketing";
  }

  @Override
  public void executeVirtualUser(ScenarioRunContext context, long userSequence)
      throws InterruptedException {
    LoadPlan plan = LoadPlan.from(context.settings());
    RandomGenerator random = ThreadLocalRandom.current();
    String holdId = holdSeat(context, plan, "u-" + userSequence, random);
    if (holdId == null || random.nextInt(100) < plan.unpaidPercent()) {
      return;
    }
    long delay = random.nextLong(plan.paymentDelayMinMillis(), plan.paymentDelayMaxMillis() + 1);
    if (waitUnlessStopped(context, delay)) {
      pay(context, holdId);
    }
  }

  /** 점유 ID. 좌석을 얻지 못하고 끝났으면 null. */
  private String holdSeat(
      ScenarioRunContext context, LoadPlan plan, String userId, RandomGenerator random)
      throws InterruptedException {
    SeatPicker seats = new SeatPicker(plan.seatCount(), plan.frontHeavy(), random);
    for (int reselects = 0; reselects <= plan.reselectLimit(); reselects++) {
      if (context.isStopRequested()) {
        return null;
      }
      LoadResponse response =
          context
              .http()
              .execute(
                  new LoadRequest(
                      HttpMethod.POST,
                      "/ticketing/seats/" + seats.next() + "/hold",
                      Map.of(
                          "X-Run-Id",
                          context.runId().toString(),
                          "Content-Type",
                          "application/json"),
                      "{\"userId\":\"" + userId + "\"}",
                      RequestKind.PRIMARY,
                      null),
                  TicketingLoadScenario::classifyHold);
      throwIfInterrupted();
      Outcome outcome = classifyHold(response);
      metrics(context).holdAnswered(context, outcome == Outcome.SUCCESS);
      if (outcome == Outcome.SUCCESS) {
        return find(HOLD_ID, response.body());
      }
      if (!canPickAnotherSeat(response, outcome)) {
        return null;
      }
    }
    return null;
  }

  private static boolean canPickAnotherSeat(LoadResponse response, Outcome outcome) {
    return outcome == Outcome.CONTENTION || "SEAT_TAKEN".equals(find(CODE, response.body()));
  }

  private void pay(ScenarioRunContext context, String holdId) throws InterruptedException {
    long startNanos = System.nanoTime();
    LoadResponse response =
        context
            .http()
            .execute(
                new LoadRequest(
                    HttpMethod.POST,
                    "/ticketing/holds/" + holdId + "/payment",
                    Map.of("X-Run-Id", context.runId().toString()),
                    null,
                    RequestKind.AUXILIARY,
                    "payment"),
                TicketingLoadScenario::classifyPayment);
    double latencyMillis = (System.nanoTime() - startNanos) / 1_000_000.0;
    throwIfInterrupted();
    if (classifyPayment(response) == Outcome.SUCCESS) {
      metrics(context).paymentSucceeded(context, latencyMillis);
    }
  }

  /**
   * 기능 명세 §5.1 의 응답 표. 상태 코드만으로는 거절과 경합 실패를 가를 수 없어 본문의 {@code code} 를 본다. 표에 없는 응답은 요청을 잘못 보냈거나
   * 실험이 이미 끝난 것이므로 거절로 숨기지 않고 실패로 센다.
   */
  static Outcome classifyHold(LoadResponse response) {
    if (isSuccess(response)) {
      return Outcome.SUCCESS;
    }
    if (response.isTransportError() || response.statusCode() >= 500) {
      return Outcome.FAILURE;
    }
    if (response.statusCode() == 429) {
      return Outcome.REJECTED;
    }
    return switch (find(CODE, response.body())) {
      case "SEAT_TAKEN", "SOLD_OUT", "ADMISSION_REQUIRED" -> Outcome.REJECTED;
      case "LOCK_TIMEOUT", "RETRY_EXHAUSTED" -> Outcome.CONTENTION;
      case null, default -> Outcome.FAILURE;
    };
  }

  /** 결제에서만 나오는 코드를 더한다. 보조 요청이라 load-runner 는 이 분류를 세지 않는다. */
  static Outcome classifyPayment(LoadResponse response) {
    return "HOLD_EXPIRED".equals(find(CODE, response.body()))
        ? Outcome.REJECTED
        : classifyHold(response);
  }

  private static boolean isSuccess(LoadResponse response) {
    return !response.isTransportError()
        && response.statusCode() >= 200
        && response.statusCode() < 300;
  }

  private static String find(Pattern pattern, String body) {
    if (body == null) {
      return null;
    }
    Matcher matcher = pattern.matcher(body);
    return matcher.find() ? matcher.group(1) : null;
  }

  private RunMetrics metrics(ScenarioRunContext context) {
    synchronized (metricsByRun) {
      return metricsByRun.computeIfAbsent(context, key -> new RunMetrics(System::nanoTime));
    }
  }

  /** 기다리는 동안 중단이 요청되면 바로 그만두고 false 를 돌려준다. */
  private static boolean waitUnlessStopped(ScenarioRunContext context, long millis)
      throws InterruptedException {
    long deadline = System.nanoTime() + millis * 1_000_000;
    while (!context.isStopRequested()) {
      long remaining = (deadline - System.nanoTime()) / 1_000_000;
      if (remaining <= 0) {
        return true;
      }
      Thread.sleep(Math.min(remaining, STOP_CHECK_MILLIS));
    }
    return false;
  }

  /** 호출기는 인터럽트를 전송 실패로 돌려주고 표시만 남긴다. 중단으로 끊긴 요청은 답을 모르므로 지표에 넣지 않고 끝낸다. */
  private static void throwIfInterrupted() throws InterruptedException {
    if (Thread.interrupted()) {
      throw new InterruptedException("부하 중단");
    }
  }
}
