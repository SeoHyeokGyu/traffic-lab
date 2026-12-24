package lab.traffic.ticketing.internal;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import lab.traffic.ticketing.TicketingServiceTestBase;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

/** 검증식마다 틀린 데이터를 넣어 잡아내는지 본다. 실제 경합으로 만든 중복 판매는 SeatHoldConcurrencyTest 가 본다. */
class RunVerifierTest extends TicketingServiceTestBase {

  @Test
  void reportsOnlyTheChecksOfThisStrategy() {
    UUID runId = prepare(settings("no-queue", Map.of()));

    var verification = verify(runId);

    assertThat(verification.passed()).isTrue();
    assertThat(verification.mismatchCounts())
        .containsOnlyKeys(
            "noDoubleSale", "confirmedEqualsPaid", "noStaleHold", "holdResponsesRecorded");
    assertThat(verification.samples()).isEmpty();
    assertThat(verification.truncated()).isFalse();
  }

  @Test
  void verifyNeedsAPreparedRunAndAStart() {
    UUID runId = prepare(settings("no-lock", Map.of()));

    assertThat(get(runId, "verify").code()).isEqualTo(404);
    assertThat(post(UUID.randomUUID(), "verify", null).code()).isEqualTo(404);
  }

  @Test
  void countsEveryMismatchButCapsTheSamples() {
    UUID runId = prepare(settings("no-lock", Map.of("seatCount", 300)));
    // 좌석 120개를 두 명씩에게 판 것으로 만든다. 응답은 한 번도 하지 않았고 결제 기록도 없다.
    jdbc.sql(
            """
            INSERT INTO seat_hold (hold_id, run_id, seat_id, user_id, status, held_at, expires_at, paid_at)
            SELECT gen_random_uuid(), s.run_id, s.seat_id, 'u-' || n, 'PAID', now(), now(), now()
            FROM (SELECT * FROM seat WHERE run_id = ? ORDER BY seat_id LIMIT 120) s,
                 generate_series(1, 2) n
            """)
        .param(runId)
        .update();
    jdbc.sql("UPDATE seat SET status = 'SOLD' WHERE run_id = ? AND row_label = 'A'")
        .param(runId)
        .update();

    var verification = verify(runId);

    assertThat(verification.passed()).isFalse();
    assertThat(verification.mismatchCounts())
        .isEqualTo(
            Map.of(
                "noDoubleSale", 120,
                "confirmedEqualsPaid", 25,
                "noStaleHold", 0,
                "holdResponsesRecorded", 240));
    assertThat(verification.truncated()).isTrue();
    assertThat(verification.samples()).hasSizeLessThanOrEqualTo(100);
    assertThat(verification.samples())
        .extracting(sample -> sample.get("checkId"))
        .contains("noDoubleSale", "confirmedEqualsPaid", "holdResponsesRecorded");
  }

  /** 만료 작업이 풀지 못한 점유는 불일치다. 다른 세션이 잡은 행은 만료 작업이 건너뛴다. */
  @Test
  void findsAHoldTheExpiryJobMissed() throws SQLException {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("holdSeconds", 1)));
    hold(runId, "A-7", "u-1");
    try (Connection blocker = openConnection()) {
      blocker.setAutoCommit(false);
      blocker.createStatement().execute("SELECT 1 FROM seat_hold FOR UPDATE");
      sleep(2100);

      var verification = verify(runId);

      assertThat(verification.mismatchCounts()).containsEntry("noStaleHold", 1);
      assertThat(verification.samples())
          .singleElement()
          .satisfies(sample -> assertThat(sample.get("detail")).contains("A-7", "u-1"));
    }
  }

  /** 만료 시각 바로 뒤, 만료 작업이 아직 돌지 않은 순간에 검증해도 불일치로 세지 않는다. */
  @RepeatedTest(20)
  void aHoldThatJustExpiredIsNotStale() {
    UUID runId = prepare(settings("pessimistic-lock", Map.of("holdSeconds", 1)));
    hold(runId, "A-1", "u-1");
    sleep(900 + (long) (Math.random() * 1200));

    assertThat(verify(runId).passed()).isTrue();
  }
}
