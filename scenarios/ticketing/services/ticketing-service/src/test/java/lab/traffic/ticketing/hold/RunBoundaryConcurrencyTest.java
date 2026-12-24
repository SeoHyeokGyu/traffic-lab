package lab.traffic.ticketing.hold;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import lab.traffic.ticketing.TicketingServiceTestBase;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;

/** 실험이 끝나는 순간에 처리 중이거나 늦게 도착한 요청. */
class RunBoundaryConcurrencyTest extends TicketingServiceTestBase {

  private static final int REPEATS = 20;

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

  @RepeatedTest(REPEATS)
  void paymentInFlightDuringResetLeavesNoRows() throws SQLException {
    UUID runId = prepare(settings("pessimistic-lock", Map.of()));
    Object holdId = hold(runId, "A-1", "u-1").body().get("holdId");
    CompletableFuture<Response> inFlight;
    try (Connection blocker = lockSeat(runId, "A-1")) {
      inFlight = CompletableFuture.supplyAsync(() -> pay(runId, holdId));
      await("결제가 좌석 행을 기다림", () -> waitingForLock() == 1);
      post(runId, "reset", null);
      sleep(50);
      assertThat(get(runId, "reset").body()).containsEntry("state", "RUNNING");
      blocker.rollback();
    }

    assertThat(inFlight.join().code()).isEqualTo(200);
    assertThat(awaitTask(runId, "reset")).containsEntry("state", "SUCCEEDED");
    assertThat(count("payment", runId)).isZero();
    assertThat(count("seat_hold", runId)).isZero();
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
}
