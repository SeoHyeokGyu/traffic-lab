package lab.traffic.ticketing.hold;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lab.traffic.ticketing.TicketingServiceTestBase;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** 결제와 만료의 경합. 순서가 중요한 테스트는 테스트 쪽에서 좌석 행을 잡아 맞춘다. */
class PaymentExpiryConcurrencyTest extends TicketingServiceTestBase {

  private static final int REPEATS = 20;

  /** 결제가 먼저 점유 행을 잡으면, 그 사이에 만료 시각이 지나도 결제가 이긴다. */
  @RepeatedTest(REPEATS)
  void paymentThatLockedTheHoldFirstBeatsExpiry() throws SQLException {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("holdSeconds", 1)));
    Object holdId = hold(runId, "A-1", "u-1").body().get("holdId");
    // 만료 직전에 결제를 시작해, 점유 행을 잡은 채 만료 뒤의 만료 작업을 한 번 이상 맞게 한다.
    sleep(700);
    CompletableFuture<Response> payment;
    try (Connection blocker = lockSeat(runId, "A-1")) {
      payment = CompletableFuture.supplyAsync(() -> pay(runId, holdId));
      await("결제가 점유 행을 잡고 좌석 행을 기다림", () -> waitingForLock() == 1);
      sleep(1600);
      assertThat(expired(runId)).isTrue();
      blocker.rollback();
    }

    assertThat(payment.join().code()).isEqualTo(200);
    assertOneWinner(runId, holdId, payment.join());
    assertThat(metric("ticketing_hold_expired_total", runId)).isZero();
  }

  private boolean expired(UUID runId) {
    return jdbc.sql(
            """
            SELECT bool_and(expires_at < clock_timestamp() - interval '1 second')
            FROM seat_hold WHERE run_id = ?
            """)
        .param(runId)
        .query(Boolean.class)
        .single();
  }

  /** 만료 작업이 점유 행을 잡고 아직 커밋하지 않은 사이의 결제는 만료 시각만으로 거절된다. */
  @RepeatedTest(REPEATS)
  void paymentWhileExpiryIsCommittingIsRefused() throws SQLException {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("holdSeconds", 1)));
    Object holdId = hold(runId, "A-1", "u-1").body().get("holdId");
    Response payment;
    try (Connection blocker = lockSeat(runId, "A-1")) {
      await("만료 작업이 점유 행을 잡고 좌석 행을 기다림", () -> waitingForLock() == 1);
      var attempt = CompletableFuture.supplyAsync(() -> pay(runId, holdId));
      sleep(50);
      blocker.rollback();
      payment = attempt.join();
    }

    assertThat(payment.body()).containsEntry("code", "HOLD_EXPIRED");
    await("만료", () -> count("seat", runId, "HELD") == 0);
    assertOneWinner(runId, holdId, payment);
  }

  /** 만료 시각 앞뒤로 결제를 흩어 보낸다. 어느 쪽이 이기든 응답, 점유, 결제, 좌석이 서로 맞는다. */
  @Test
  void paymentsAroundExpiryHaveExactlyOneWinner(TestReporter reporter) {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("seatCount", 1200)));
    int paid = 0;
    for (int round = 0; round < REPEATS; round++) {
      int offset = round * 60;
      Map<Object, CompletableFuture<Response>> payments =
          IntStream.range(0, 60)
              .mapToObj(i -> seatOf(offset + i + 1))
              .map(seatId -> hold(runId, seatId, "u").body().get("holdId"))
              .collect(Collectors.toMap(holdId -> holdId, holdId -> new CompletableFuture<>()));
      jdbc.sql(
              """
              UPDATE seat_hold SET expires_at = clock_timestamp() + random() * interval '1 second'
              WHERE run_id = ? AND status = 'HELD'
              """)
          .param(runId)
          .update();
      payments.replaceAll(
          (holdId, unused) ->
              CompletableFuture.supplyAsync(
                  () -> {
                    sleep(ThreadLocalRandom.current().nextLong(1000));
                    return pay(runId, holdId);
                  },
                  command -> Thread.ofVirtual().start(command)));
      Map<Object, Response> answers =
          payments.entrySet().stream()
              .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().join()));
      await("남은 점유 만료", () -> count("seat", runId, "HELD") == 0);
      answers.forEach((holdId, answer) -> assertOneWinner(runId, holdId, answer));
      paid += (int) answers.values().stream().filter(r -> r.code() == 200).count();
    }
    reporter.publishEntry("payment vs expiry", "paid=%d of %d".formatted(paid, REPEATS * 60));
    assertThat(paid).isBetween(1, REPEATS * 60 - 1);
    assertThat(verify(runId).passed()).isTrue();
  }

  private String seatOf(int oneBased) {
    int index = oneBased - 1;
    int row = index / 25;
    String label = row < 26 ? "" + (char) ('A' + row) : "A" + (char) ('A' + row - 26);
    return label + "-" + (index % 25 + 1);
  }

  private void assertOneWinner(UUID runId, Object holdId, Response answer) {
    Map<String, Object> row =
        jdbc.sql(
                """
                SELECT h.status AS hold, s.status AS seat, s.current_hold_id AS owner,
                       (SELECT count(*) FROM payment p WHERE p.hold_id = h.hold_id) AS payments
                FROM seat_hold h JOIN seat s ON s.run_id = h.run_id AND s.seat_id = h.seat_id
                WHERE h.run_id = ? AND h.hold_id = ?::uuid
                """)
            .params(runId, holdId.toString())
            .query()
            .singleRow();
    if (answer.code() == 200) {
      assertThat(row)
          .containsEntry("hold", "PAID")
          .containsEntry("seat", "SOLD")
          .containsEntry("owner", UUID.fromString(holdId.toString()))
          .containsEntry("payments", 1L);
    } else {
      assertThat(answer.body()).containsEntry("code", "HOLD_EXPIRED");
      assertThat(row)
          .containsEntry("hold", "EXPIRED")
          .containsEntry("seat", "AVAILABLE")
          .containsEntry("payments", 0L);
    }
  }

  /** 점유, 결제, 만료를 짧은 점유 시간으로 섞는다. 서로 맞물려 멈추면 PostgreSQL 이 하나를 죽이고 500 이 나온다. */
  @ParameterizedTest
  @ValueSource(strings = {"no-lock", "pessimistic-lock"})
  void holdPaymentAndExpiryDoNotDeadlock(String strategyId, TestReporter reporter)
      throws Exception {
    UUID runId = prepare(settings(strategyId, Map.of("seatCount", 2, "holdSeconds", 1)));
    long statisticsBefore = deadlocks();
    long logBefore = deadlocksInServerLog();
    AtomicBoolean stop = new AtomicBoolean();
    List<String> answers = Collections.synchronizedList(new ArrayList<>());
    try (var people = Executors.newVirtualThreadPerTaskExecutor();
        Connection reopening = openConnection()) {
      List<Future<?>> running = new ArrayList<>();
      for (int i = 0; i < 40; i++) {
        String userId = "u-" + i;
        running.add(
            people.submit(
                () -> {
                  while (!stop.get()) {
                    holdThenPay(runId, userId, reopening, answers);
                  }
                  return null;
                }));
      }
      sleep(12_000);
      stop.set(true);
      for (Future<?> person : running) {
        person.get();
      }
    }

    Map<String, Long> counts =
        answers.stream()
            .collect(Collectors.groupingBy(a -> a, TreeMap::new, Collectors.counting()));
    reporter.publishEntry("hold, payment, expiry " + strategyId, counts.toString());
    // 만료 작업이 희생되면 5xx 없이 다음 주기에 다시 돈다. 그래서 응답과 DB 를 따로 보고, 하나가 실패해도 나머지를 확인한다.
    assertAll(
        () ->
            assertThat(counts.keySet())
                .as("응답별 수 %s", counts)
                .isSubsetOf(
                    "201 null", "200 null", "409 SEAT_TAKEN", "409 SOLD_OUT", "409 HOLD_EXPIRED"),
        () -> assertThat(deadlocksInServerLog()).as("서버 로그의 교착").isEqualTo(logBefore),
        () -> assertThat(deadlocks()).as("통계의 교착").isEqualTo(statisticsBefore),
        () ->
            assertThat(counts)
                .as("결제와 만료가 모두 일어나야 경합을 본 것이다")
                .containsKeys("200 null", "409 HOLD_EXPIRED"));
  }

  private void holdThenPay(UUID runId, String userId, Connection reopening, List<String> answers)
      throws SQLException {
    String seatId = ThreadLocalRandom.current().nextBoolean() ? "A-1" : "A-2";
    Response held = hold(runId, seatId, userId);
    answers.add(held.code() + " " + held.body().get("code"));
    if (held.code() != 201) {
      return;
    }
    // 만료 작업과 같은 순간에 닿도록 점유 시간 앞뒤로 결제한다.
    sleep(ThreadLocalRandom.current().nextLong(800, 1300));
    Response paid = pay(runId, held.body().get("holdId"));
    answers.add(paid.code() + " " + paid.body().get("code"));
    // 팔린 좌석을 되돌려 경합을 이어 간다. 한 번에 한 행만 잡아 이 문장이 교착을 만들지 않게 한다.
    synchronized (reopening) {
      try (var statement =
          reopening.prepareStatement(
              "UPDATE seat SET status = 'AVAILABLE' WHERE run_id = ? AND seat_id = ? AND status = 'SOLD'")) {
        statement.setObject(1, runId);
        statement.setString(2, seatId);
        statement.executeUpdate();
      }
    }
  }

  private long deadlocks() {
    // 통계는 트랜잭션이 끝난 뒤 최대 1초까지 늦게 반영된다.
    sleep(1100);
    return jdbc.sql("SELECT deadlocks FROM pg_stat_database WHERE datname = current_database()")
        .query(Long.class)
        .single();
  }
}
