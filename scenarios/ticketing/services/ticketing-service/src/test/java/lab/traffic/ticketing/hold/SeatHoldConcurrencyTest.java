package lab.traffic.ticketing.hold;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import lab.traffic.ticketing.TicketingServiceTestBase;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestReporter;

/** 실제 PostgreSQL 에서의 경합. 두 트랜잭션의 순서가 중요한 테스트는 테스트 쪽에서 행을 잡아 순서를 맞춘다. 서비스 코드에는 지연을 넣지 않는다. */
class SeatHoldConcurrencyTest extends TicketingServiceTestBase {

  private static final int REPEATS = 20;
  private static final int PEOPLE = 60;
  private static final int SEATS = 3;

  /** 여러 사람이 적은 좌석에 몰린다. 한 좌석에 살아 있는 점유가 둘이 되는 순간이 없다. */
  @RepeatedTest(REPEATS)
  void pessimisticLockNeverSellsASeatTwice() throws Exception {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("seatCount", SEATS)));

    List<Object> holds = rush(runId);

    assertThat(seatsWithSeveralLiveHolds(runId)).isZero();
    assertThat(holds).hasSize(SEATS);
    payAll(runId, holds);
    var verification = verify(runId);
    assertThat(verification.passed()).as("%s", verification).isTrue();
    assertThat(count("payment", runId)).isEqualTo(SEATS);
  }

  /** 같은 부하에서 "락 없음"은 중복 판매가 난다. 얼마나 자주 나는지는 환경에 달려 있어 단언하지 않고 남긴다. 중복 판매 자체는 아래 테스트가 보장한다. */
  @RepeatedTest(REPEATS)
  void noLockUnderTheSameLoad(RepetitionInfo repetition, TestReporter reporter) throws Exception {
    UUID runId = prepare(settings("no-lock", Map.of("seatCount", SEATS)));

    List<Object> holds = rush(runId);
    payAll(runId, holds);

    var verification = verify(runId);
    int doubleSold = verification.mismatchCounts().get("noDoubleSale");
    reporter.publishEntry(
        "no-lock " + repetition.getCurrentRepetition(),
        "holds=%d doubleSoldSeats=%d/%d".formatted(holds.size(), doubleSold, SEATS));
    // 결제 수가 좌석 수를 넘은 만큼이 불일치다.
    assertThat(verification.mismatchCounts())
        .containsEntry("confirmedEqualsPaid", holds.size() - SEATS)
        .containsEntry("holdResponsesRecorded", 0);
    assertThat(verification.passed()).isEqualTo(holds.size() == SEATS);
  }

  /** 두 점유가 모두 좌석을 읽은 뒤에 갱신하게 하면 "락 없음"은 늘 두 번 판다. */
  @RepeatedTest(REPEATS)
  void noLockSellsTheSameSeatTwice() throws SQLException {
    UUID runId = prepare(settings("no-lock", Map.of()));

    List<Response> responses = holdTwiceAtOnce(runId);

    assertThat(responses).extracting(Response::code).containsExactly(201, 201);
    assertThat(seatsWithSeveralLiveHolds(runId)).isEqualTo(1);
    payAll(runId, responses.stream().map(r -> r.body().get("holdId")).toList());
    var verification = verify(runId);
    assertThat(verification.passed()).isFalse();
    assertThat(verification.mismatchCounts())
        .isEqualTo(
            Map.of(
                "noDoubleSale", 1,
                "confirmedEqualsPaid", 1,
                "noStaleHold", 0,
                "holdResponsesRecorded", 0));
    assertThat(verification.samples().getFirst().get("detail"))
        .startsWith("좌석 A-1: 확정 2건 (")
        .contains("u-1", "u-2");
  }

  /** 같은 순서를 만들어도 비관적 락은 한 명만 받는다. */
  @RepeatedTest(REPEATS)
  void pessimisticLockLetsOnlyOneThrough() throws SQLException {
    UUID runId = prepare(settings("pessimistic-lock", Map.of()));

    List<Response> responses = holdTwiceAtOnce(runId);

    assertThat(responses).extracting(Response::code).containsExactlyInAnyOrder(201, 409);
    assertThat(count("seat_hold", runId)).isEqualTo(1);
  }

  private List<Response> holdTwiceAtOnce(UUID runId) throws SQLException {
    try (Connection blocker = lockSeat(runId, "A-1")) {
      var first = CompletableFuture.supplyAsync(() -> hold(runId, "A-1", "u-1"));
      var second = CompletableFuture.supplyAsync(() -> hold(runId, "A-1", "u-2"));
      await("두 점유가 좌석 행을 기다림", () -> waitingForLock() == 2);
      blocker.rollback();
      return List.of(first.join(), second.join());
    }
  }

  /** 결제가 먼저 점유 행을 잡으면, 그 사이에 만료 시각이 지나도 결제가 이긴다. */
  @RepeatedTest(REPEATS)
  void paymentThatLockedTheHoldFirstBeatsExpiry() throws SQLException {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("holdSeconds", 1)));
    Object holdId = hold(runId, "A-1", "u-1").body().get("holdId");
    CompletableFuture<Response> payment;
    try (Connection blocker = lockSeat(runId, "A-1")) {
      payment = CompletableFuture.supplyAsync(() -> pay(runId, holdId));
      await("결제가 점유 행을 잡고 좌석 행을 기다림", () -> waitingForLock() == 1);
      // 만료 시각이 지나고 만료 작업이 한 번 이상 돈다.
      sleep(1200);
      blocker.rollback();
    }

    assertThat(payment.join().code()).isEqualTo(200);
    assertOneWinner(runId, holdId, payment.join());
  }

  /** 만료 작업이 먼저 점유 행을 잡으면 결제는 만료로 끝난다. */
  @RepeatedTest(REPEATS)
  void expiryThatLockedTheHoldFirstBeatsPayment() throws SQLException {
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
      List<String> seats = IntStream.rangeClosed(1, 60).mapToObj(this::seatOf).skip(0).toList();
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
  @Test
  void holdPaymentAndExpiryDoNotDeadlock() throws Exception {
    UUID runId = prepare(settings("no-lock", Map.of("seatCount", 2, "holdSeconds", 1)));
    long deadlocksBefore = deadlocks();
    AtomicBoolean stop = new AtomicBoolean();
    List<String> answers = Collections.synchronizedList(new ArrayList<>());
    try (var people = Executors.newVirtualThreadPerTaskExecutor()) {
      for (int i = 0; i < 40; i++) {
        String userId = "u-" + i;
        people.submit(
            () -> {
              while (!stop.get()) {
                Response held =
                    hold(runId, ThreadLocalRandom.current().nextBoolean() ? "A-1" : "A-2", userId);
                answers.add(held.code() + " " + held.body().get("code"));
                if (held.code() == 201) {
                  // 만료 작업과 같은 순간에 닿도록 점유 시간 앞뒤로 결제한다. 팔린 좌석은 되돌려 경합을 이어 간다.
                  sleep(ThreadLocalRandom.current().nextLong(800, 1300));
                  Response paid = pay(runId, held.body().get("holdId"));
                  answers.add(paid.code() + " " + paid.body().get("code"));
                  jdbc.sql("UPDATE seat SET status = 'AVAILABLE' WHERE run_id = ?")
                      .param(runId)
                      .update();
                }
              }
            });
      }
      sleep(15_000);
      stop.set(true);
    }

    assertThat(answers)
        .contains("200 null", "409 HOLD_EXPIRED")
        .allMatch(
            List.of("201 null", "200 null", "409 SEAT_TAKEN", "409 SOLD_OUT", "409 HOLD_EXPIRED")
                ::contains);
    assertThat(deadlocks()).isEqualTo(deadlocksBefore);
  }

  /** reset 은 처리 중인 점유가 커밋할 때까지 기다린 뒤에 지운다. */
  @RepeatedTest(REPEATS)
  void holdInFlightDuringResetLeavesNoRows(RepetitionInfo repetition) throws SQLException {
    String strategyId = repetition.getCurrentRepetition() % 2 == 0 ? "no-lock" : "pessimistic-lock";
    UUID runId = prepare(settings(strategyId, Map.of()));
    CompletableFuture<Response> inFlight;
    try (Connection blocker = lockSeat(runId, "A-1")) {
      inFlight = CompletableFuture.supplyAsync(() -> hold(runId, "A-1", "u-1"));
      await("점유가 좌석 행을 기다림", () -> waitingForLock() == 1);

      post(runId, "reset", null);
      sleep(50);

      assertThat(get(runId, "reset").body()).containsEntry("state", "RUNNING");
      assertThat(hold(runId, "A-2", "u-2").body()).containsEntry("code", "RUN_NOT_ACTIVE");
      assertThat(post(UUID.randomUUID(), "prepare", settings("no-lock", Map.of())).code())
          .isEqualTo(409);
      blocker.rollback();
    }

    assertThat(inFlight.join().code()).isEqualTo(201);
    assertThat(awaitTask(runId, "reset")).containsEntry("state", "SUCCEEDED");
    assertThat(count("seat_hold", runId)).isZero();
    assertThat(count("seat", runId)).isZero();
  }

  /** 앞 실험의 요청이 reset 과 다음 prepare 내내 계속 들어온다. */
  @RepeatedTest(REPEATS)
  void lateRequestsOfTheOldRunNeverTouchTheNextOne() throws Exception {
    UUID old = prepare(settings("no-lock", Map.of()));
    AtomicBoolean stop = new AtomicBoolean();
    CountDownLatch started = new CountDownLatch(20);
    UUID next;
    try (var people = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<?>> late = new ArrayList<>();
      for (int i = 0; i < 20; i++) {
        String seatId = "A-" + (i + 1);
        late.add(
            people.submit(
                () -> {
                  while (!stop.get()) {
                    hold(old, seatId, "late");
                    started.countDown();
                  }
                }));
      }
      started.await();
      reset(old);
      next = prepare(settings("no-lock", Map.of()));
      sleep(50);
      stop.set(true);
      for (Future<?> person : late) {
        person.get();
      }
    }

    assertThat(count("seat_hold", old)).isZero();
    assertThat(count("seat", old)).isZero();
    assertThat(count("seat_hold", next)).isZero();
    assertThat(count("seat", next, "AVAILABLE")).isEqualTo(30);
  }

  /** 검증은 마지막 점유가 커밋하고 응답 수에 잡힌 뒤에 센다. */
  @RepeatedTest(REPEATS)
  void verifyWaitsForTheLastRequest() throws SQLException {
    UUID runId = prepare(settings("pessimistic-lock", Map.of()));
    CompletableFuture<Response> inFlight;
    try (Connection blocker = lockSeat(runId, "A-1")) {
      inFlight = CompletableFuture.supplyAsync(() -> hold(runId, "A-1", "u-1"));
      await("점유가 좌석 행을 기다림", () -> waitingForLock() == 1);
      post(runId, "verify", null);
      sleep(50);
      assertThat(get(runId, "verify").body()).containsEntry("state", "RUNNING");
      blocker.rollback();
    }

    assertThat(verify(runId).passed()).isTrue();
    assertThat(inFlight.join().code()).isEqualTo(201);
    assertThat(count("seat_hold", runId)).isEqualTo(1);
    assertThat(hold(runId, "A-2", "u-2").body()).containsEntry("code", "RUN_NOT_ACTIVE");
  }

  /** 모두 동시에 출발해 좌석마다 한 번씩 노린다. 성공한 점유 ID 를 돌려준다. */
  private List<Object> rush(UUID runId) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    try (var people = Executors.newVirtualThreadPerTaskExecutor()) {
      List<Future<Response>> attempts = new ArrayList<>();
      for (int i = 0; i < PEOPLE; i++) {
        String seatId = "A-" + (i % SEATS + 1);
        String userId = "u-" + i;
        attempts.add(
            people.submit(
                () -> {
                  start.await();
                  return hold(runId, seatId, userId);
                }));
      }
      start.countDown();
      List<Object> holds = new ArrayList<>();
      for (Future<Response> attempt : attempts) {
        Response response = attempt.get();
        if (response.code() == 201) {
          holds.add(response.body().get("holdId"));
        } else {
          assertThat(response.body()).containsEntry("code", "SEAT_TAKEN");
        }
      }
      return holds;
    }
  }

  private void payAll(UUID runId, List<Object> holds) {
    var payments =
        holds.stream().map(id -> CompletableFuture.supplyAsync(() -> pay(runId, id))).toList();
    assertThat(payments).allSatisfy(p -> assertThat(p.join().code()).isEqualTo(200));
  }

  private long seatsWithSeveralLiveHolds(UUID runId) {
    return jdbc.sql(
            """
            SELECT count(*) FROM (
              SELECT 1 FROM seat_hold WHERE run_id = ? AND status IN ('HELD', 'PAID')
              GROUP BY seat_id HAVING count(*) > 1) AS several
            """)
        .param(runId)
        .query(Long.class)
        .single();
  }

  private long count(String table, UUID runId, String status) {
    return jdbc.sql("SELECT count(*) FROM " + table + " WHERE run_id = ? AND status = ?")
        .params(runId, status)
        .query(Long.class)
        .single();
  }

  private long deadlocks() {
    // 통계는 트랜잭션이 끝난 뒤 최대 1초까지 늦게 반영된다.
    sleep(1100);
    return jdbc.sql("SELECT deadlocks FROM pg_stat_database WHERE datname = current_database()")
        .query(Long.class)
        .single();
  }
}
