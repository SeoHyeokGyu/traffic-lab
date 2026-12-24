package lab.traffic.ticketing.hold;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import lab.traffic.ticketing.TicketingServiceTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 부하 경로 API 의 응답과 만료, 매진, 지표. */
class SeatApiTest extends TicketingServiceTestBase {

  @ParameterizedTest
  @ValueSource(strings = {"no-lock", "pessimistic-lock", "no-queue"})
  void holdsThenPays(String strategyId) {
    UUID runId = prepare(settings(strategyId, Map.of("holdSeconds", 20)));

    var held = hold(runId, "A-12", "u-1");

    assertThat(held.code()).isEqualTo(201);
    assertThat(held.body()).containsOnlyKeys("holdId", "seatId", "expiresAt");
    assertThat(held.body()).containsEntry("seatId", "A-12");
    UUID holdId = UUID.fromString((String) held.body().get("holdId"));
    assertThat(seat(runId, "A-12"))
        .containsEntry("status", "HELD")
        .containsEntry("current_hold_id", holdId);
    assertThat(holdDuration(holdId)).isEqualTo(Duration.ofSeconds(20));
    assertThat(refusal(hold(runId, "A-12", "u-2"))).isEqualTo("409 SEAT_TAKEN");

    var paid = pay(runId, holdId);

    assertThat(paid.code()).isEqualTo(200);
    assertThat(paid.body()).containsOnlyKeys("paymentId", "holdId", "seatId");
    assertThat(seat(runId, "A-12"))
        .containsEntry("status", "SOLD")
        .containsEntry("current_hold_id", holdId);
    assertThat(refusal(hold(runId, "A-12", "u-2"))).isEqualTo("409 SEAT_TAKEN");
    // 같은 결제를 다시 보내면 처음 결과를 돌려준다.
    assertThat(pay(runId, holdId)).isEqualTo(paid);
    assertThat(count("payment", runId)).isEqualTo(1);
    assertThat(verify(runId).passed()).isTrue();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "abc", "1-1-1-1-1"})
  void rejectsAMissingOrMalformedRunId(String header) {
    prepare(settings("no-lock", Map.of()));

    for (String path : List.of("/seats/A-1/hold", "/holds/" + UUID.randomUUID() + "/payment")) {
      var response =
          exchange(
              client -> {
                var request = client.post().uri(path).body(Map.of("userId", "u-1"));
                return header == null ? request : request.header("X-Run-Id", header);
              });
      assertThat(refusal(response)).isEqualTo("400 RUN_ID_REQUIRED");
    }
  }

  @Test
  void rejectsRunsThatAreNotActive() {
    UUID first = prepare(settings("no-lock", Map.of()));
    Object holdId = hold(first, "A-1", "u-1").body().get("holdId");
    assertThat(refusal(hold(UUID.randomUUID(), "A-1", "u-1"))).isEqualTo("409 RUN_NOT_ACTIVE");
    reset(first);
    assertThat(refusal(hold(first, "A-1", "u-1"))).isEqualTo("409 RUN_NOT_ACTIVE");

    UUID second = prepare(settings("no-lock", Map.of()));

    assertThat(refusal(hold(first, "A-1", "late"))).isEqualTo("409 RUN_NOT_ACTIVE");
    assertThat(refusal(pay(first, holdId))).isEqualTo("409 RUN_NOT_ACTIVE");
    assertThat(refusal(pay(second, holdId))).isEqualTo("404 HOLD_NOT_FOUND");
    assertThat(count("seat_hold", second)).isZero();
  }

  @Test
  void rejectsRequestsWhileTheRunIsStillPreparing() throws SQLException {
    UUID runId = UUID.randomUUID();
    try (Connection blocker = openConnection()) {
      blocker.setAutoCommit(false);
      blocker.createStatement().execute("LOCK TABLE seat IN ACCESS SHARE MODE");
      startPrepare(runId, settings("no-lock", Map.of()));

      assertThat(refusal(hold(runId, "A-1", "u-1"))).isEqualTo("409 RUN_NOT_ACTIVE");
      blocker.rollback();
    }
    awaitTask(runId, "prepare");
    assertThat(hold(runId, "A-1", "u-1").code()).isEqualTo(201);
  }

  @Test
  void rejectsUnknownSeatsHoldsAndUsers() {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("seatCount", 30)));

    assertThat(refusal(hold(runId, "B-6", "u-1"))).isEqualTo("404 SEAT_NOT_FOUND");
    assertThat(refusal(hold(runId, "A-1", " "))).isEqualTo("400 USER_ID_REQUIRED");
    assertThat(refusal(pay(runId, UUID.randomUUID()))).isEqualTo("404 HOLD_NOT_FOUND");
    assertThat(refusal(pay(runId, "x"))).isEqualTo("404 HOLD_NOT_FOUND");
    assertThat(count("seat_hold", runId)).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = {"no-lock", "pessimistic-lock"})
  void releasesExpiredHoldsAndRefusesTheirPayment(String strategyId) {
    UUID runId = prepare(settings(strategyId, Map.of("holdSeconds", 1)));
    Object paidHold = hold(runId, "A-1", "u-1").body().get("holdId");
    pay(runId, paidHold);
    Object expiredHold = hold(runId, "A-2", "u-2").body().get("holdId");

    await("만료", () -> "AVAILABLE".equals(seat(runId, "A-2").get("status")));

    assertThat(refusal(pay(runId, expiredHold))).isEqualTo("409 HOLD_EXPIRED");
    assertThat(seat(runId, "A-1")).containsEntry("status", "SOLD");
    assertThat(metric("ticketing_hold_expired_total", runId)).isEqualTo(1);
    assertThat(hold(runId, "A-2", "u-3").code()).isEqualTo(201);
    assertThat(count("payment", runId)).isEqualTo(1);
  }

  /** 만료 작업이 아직 풀지 않은 사이에도 만료 시각이 지난 결제는 받지 않는다. */
  @Test
  void refusesPaymentAfterExpiryEvenBeforeTheJobRuns() {
    UUID runId = prepare(settings("pessimistic-lock", Map.of()));
    Object holdId = hold(runId, "A-1", "u-1").body().get("holdId");
    expireNow(runId, holdId);

    assertThat(refusal(pay(runId, holdId))).isEqualTo("409 HOLD_EXPIRED");
  }

  /** "락 없음"에서는 뒤의 점유가 좌석을 차지한다. 앞 점유가 만료돼도 그 좌석을 풀면 안 된다. */
  @Test
  void expiryLeavesASeatThatBelongsToAnotherHold() {
    UUID runId = prepare(settings("no-lock", Map.of()));
    Object first = hold(runId, "A-1", "u-1").body().get("holdId");
    UUID second = overwriteHold(runId, "A-1");

    expireNow(runId, first);
    await("첫 점유 만료", () -> "EXPIRED".equals(holdStatus(first)));

    assertThat(seat(runId, "A-1"))
        .containsEntry("status", "HELD")
        .containsEntry("current_hold_id", second);
    assertThat(metric("ticketing_hold_expired_total", runId)).isZero();
  }

  @Test
  void soldOutMeansEverySeatIsConfirmedNotMerelyHeld() {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("seatCount", 2)));
    Object first = hold(runId, "A-1", "u-1").body().get("holdId");
    Object second = hold(runId, "A-2", "u-2").body().get("holdId");
    pay(runId, first);
    sleep(1500);

    assertThat(refusal(hold(runId, "A-2", "u-3"))).isEqualTo("409 SEAT_TAKEN");
    assertThat(get(runId, "status").body())
        .containsEntry("endConditionMet", false)
        .doesNotContainKey("reason");

    pay(runId, second);

    await("매진", () -> (boolean) get(runId, "status").body().get("endConditionMet"));
    assertThat(get(runId, "status").body()).containsEntry("reason", "매진");
    assertThat(refusal(hold(runId, "A-2", "u-3"))).isEqualTo("409 SOLD_OUT");
  }

  /** 결제가 좌석보다 많아도 팔리지 않은 좌석이 있으면 매진이 아니다. */
  @Test
  void paymentsOutnumberingSeatsAreNotSoldOut() {
    UUID runId = prepare(settings("no-lock", Map.of("seatCount", 2)));
    Object first = hold(runId, "A-1", "u-1").body().get("holdId");
    UUID second = overwriteHold(runId, "A-1");
    pay(runId, first);
    pay(runId, second);

    await("중복 판매 지표", () -> metric("ticketing_double_sold", runId) == 1);

    assertThat(count("payment", runId)).isEqualTo(2);
    assertThat(get(runId, "status").body()).containsEntry("endConditionMet", false);
  }

  @Test
  void metricsCarryTheRunIdAndDisappearWithTheRun() {
    UUID runId = prepare(settings("pessimistic-lock", Map.of()));
    hold(runId, "A-1", "u-1");

    assertThat(metric("ticketing_hold_expired_total", runId)).isZero();
    assertThat(metric("ticketing_double_sold", runId)).isZero();
    assertThat(metric("ticketing_lock_wait_seconds_count", runId)).isEqualTo(1);
    assertThat(management("/actuator/prometheus")).contains("ticketing_lock_wait_seconds_bucket{");

    reset(runId);

    assertThat(management("/actuator/prometheus")).doesNotContain(runId.toString());
  }

  /** 같은 대기는 어느 전략에서든 경합 실패다. 늦게 온 쪽은 락을 두 번 이어서 기다려 문장 제한 시간에 닿는다. */
  @ParameterizedTest
  @ValueSource(strings = {"no-lock", "pessimistic-lock"})
  void lockTimeoutIsContention(String strategyId) throws SQLException {
    UUID runId = prepare(settings(strategyId, Map.of()));
    long startNanos;
    try (Connection blocker = lockSeat(runId, "A-1")) {
      startNanos = System.nanoTime();
      var first = CompletableFuture.supplyAsync(() -> hold(runId, "A-1", "u-1"));
      sleep(500);
      var second = CompletableFuture.supplyAsync(() -> hold(runId, "A-1", "u-2"));

      assertThat(refusal(first.join())).isEqualTo("409 LOCK_TIMEOUT");
      assertThat(refusal(second.join())).isEqualTo("409 LOCK_TIMEOUT");
      blocker.rollback();
    }

    // 락 대기 3초 + 문장 여유 1초, 늦게 온 쪽은 0.5초 뒤에 시작했다.
    assertThat(Duration.ofNanos(System.nanoTime() - startNanos))
        .isBetween(Duration.ofMillis(4400), Duration.ofMillis(5500));
    assertThat(count("seat_hold", runId)).isZero();
    assertThat(metric("ticketing_lock_wait_seconds_count", runId)).isZero();
  }

  @Test
  void lockWaitSecondsLimitsTheWait() throws SQLException {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("lockWaitSeconds", 1)));
    try (Connection blocker = lockSeat(runId, "A-1")) {
      long startNanos = System.nanoTime();
      assertThat(refusal(hold(runId, "A-1", "u-1"))).isEqualTo("409 LOCK_TIMEOUT");
      assertThat(Duration.ofNanos(System.nanoTime() - startNanos))
          .isBetween(Duration.ofMillis(900), Duration.ofMillis(1900));
      blocker.rollback();
    }
  }

  /** 락을 얻지 못한 결제는 되돌려지고, 다시 보내면 결제된다. */
  @Test
  void paymentLockTimeoutIsContentionAndCanBeRetried() throws SQLException {
    UUID runId = prepare(settings("pessimistic-lock", Map.of()));
    Object holdId = hold(runId, "A-1", "u-1").body().get("holdId");
    try (Connection blocker = lockSeat(runId, "A-1")) {
      assertThat(refusal(pay(runId, holdId))).isEqualTo("409 LOCK_TIMEOUT");
      blocker.rollback();
    }

    assertThat(count("payment", runId)).isZero();
    assertThat(pay(runId, holdId).code()).isEqualTo(200);
  }

  /** 점유 풀이 고갈되면 점유는 5xx 지만 만료, 상태, health, 검증은 계속된다. */
  @Test
  void exhaustedPoolIsAFailureAndDoesNotStopTheRest() throws SQLException {
    UUID runId =
        prepare(
            settings(
                "pessimistic-lock",
                Map.of("dbPoolSize", 2, "lockWaitSeconds", 5, "holdSeconds", 1)));
    Object paidLater = hold(runId, "A-2", "u-0").body().get("holdId");
    try (Connection blocker = lockSeat(runId, "A-1")) {
      var stuck =
          List.of(
              CompletableFuture.supplyAsync(() -> hold(runId, "A-1", "u-1")),
              CompletableFuture.supplyAsync(() -> hold(runId, "A-1", "u-2")));
      await("풀 고갈", () -> waitingForLock() == 2);

      long startNanos = System.nanoTime();
      var payment = CompletableFuture.supplyAsync(() -> pay(runId, paidLater));
      var refused = hold(runId, "A-3", "u-3");
      Duration waited = Duration.ofNanos(System.nanoTime() - startNanos);

      assertThat(refused.code()).isEqualTo(503);
      assertThat(refused.body()).doesNotContainKey("code");
      assertThat(payment.join().code()).isEqualTo(503);
      assertThat(waited).isBetween(Duration.ofMillis(1900), Duration.ofMillis(3000));
      assertThat(waitingForLock()).isEqualTo(2);
      await("만료", () -> "AVAILABLE".equals(seat(runId, "A-2").get("status")));
      assertThat(waitingForLock()).isEqualTo(2);
      assertThat(get(runId, "status").code()).isEqualTo(200);
      assertThat(management("/actuator/health")).contains("\"UP\"");
      blocker.rollback();
      assertThat(stuck.stream().map(f -> f.join().code())).containsExactlyInAnyOrder(201, 409);
    }
    assertThat(verify(runId).passed()).isTrue();
  }

  private static String refusal(Response response) {
    return response.code() + " " + response.body().get("code");
  }

  private Map<String, Object> seat(UUID runId, String seatId) {
    return jdbc.sql("SELECT * FROM seat WHERE run_id = ? AND seat_id = ?")
        .params(runId, seatId)
        .query()
        .singleRow();
  }

  private String holdStatus(Object holdId) {
    return jdbc.sql("SELECT status FROM seat_hold WHERE hold_id = ?::uuid")
        .param(holdId.toString())
        .query(String.class)
        .single();
  }

  private Duration holdDuration(UUID holdId) {
    return jdbc.sql("SELECT held_at, expires_at FROM seat_hold WHERE hold_id = ?")
        .param(holdId)
        .query(
            (rs, row) ->
                Duration.between(
                    rs.getObject("held_at", OffsetDateTime.class),
                    rs.getObject("expires_at", OffsetDateTime.class)))
        .single();
  }

  private void expireNow(UUID runId, Object holdId) {
    jdbc.sql(
            "UPDATE seat_hold SET expires_at = clock_timestamp() WHERE run_id = ? AND hold_id = ?::uuid")
        .params(runId, holdId.toString())
        .update();
  }

  /** "락 없음"에서 경합이 났을 때의 두 번째 점유를 그대로 만든다. 실제 경합은 SeatHoldConcurrencyTest 가 본다. */
  private UUID overwriteHold(UUID runId, String seatId) {
    jdbc.sql("UPDATE seat SET status = 'AVAILABLE' WHERE run_id = ? AND seat_id = ?")
        .params(runId, seatId)
        .update();
    return UUID.fromString((String) hold(runId, seatId, "u-2").body().get("holdId"));
  }
}
