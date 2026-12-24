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
import lab.traffic.ticketing.TicketingServiceTestBase;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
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
}
