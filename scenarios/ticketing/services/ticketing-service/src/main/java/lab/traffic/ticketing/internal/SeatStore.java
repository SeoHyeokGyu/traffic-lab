package lab.traffic.ticketing.internal;

import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;
import lab.traffic.ticketing.internal.SeatLayout.Seat;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 실험 데이터를 만들고 지운다(기능 명세 §4.7). control 풀을 쓴다. */
@Component
class SeatStore {

  private static final int INSERT_BATCH = 1000;

  private final JdbcClient jdbc;
  private final TransactionTemplate transaction;

  SeatStore(JdbcClient jdbc, TransactionTemplate transaction) {
    this.jdbc = jdbc;
    this.transaction = transaction;
  }

  /**
   * 앞 실험이 남긴 행을 모두 지우고 좌석을 만든다. 한 트랜잭션이라 도중에 취소하거나 실패하면 좌석이 하나도 남지 않는다.
   *
   * <p>실험은 한 번에 하나라 남의 행을 걱정하지 않고 TRUNCATE 한다. DELETE 와 달리 죽은 행이 남지 않아 매 실험이 같은 상태에서 시작한다.
   */
  void recreate(UUID runId, SeatLayout layout, BooleanSupplier cancelled) {
    transaction.executeWithoutResult(
        status -> {
          limitLockWait();
          jdbc.sql("TRUNCATE payment, seat_hold, seat").update();
          for (int from = 0; from < layout.seatCount(); from += INSERT_BATCH) {
            if (cancelled.getAsBoolean()) {
              throw new IllegalStateException("준비 도중 정리(reset) 요청을 받아 취소했다");
            }
            int to = (int) Math.min((long) from + INSERT_BATCH, layout.seatCount());
            insert(runId, IntStream.range(from, to).mapToObj(layout::seat).toArray(Seat[]::new));
          }
        });
  }

  private void insert(UUID runId, Seat[] seats) {
    String[] ids = new String[seats.length];
    String[] rows = new String[seats.length];
    Integer[] numbers = new Integer[seats.length];
    for (int i = 0; i < seats.length; i++) {
      ids[i] = seats[i].id();
      rows[i] = seats[i].row();
      numbers[i] = seats[i].number();
    }
    jdbc.sql(
            """
            INSERT INTO seat (run_id, seat_id, row_label, seat_number, status, version, updated_at)
            SELECT ?, s.seat_id, s.row_label, s.seat_number, 'AVAILABLE', 0, now()
            FROM unnest(?::text[], ?::text[], ?::int[]) AS s (seat_id, row_label, seat_number)
            """)
        .param(runId)
        .param(ids)
        .param(rows)
        .param(numbers)
        .update();
  }

  /** 다른 세션이 잡은 락을 끝없이 기다리지 않는다. 작업이 실패로 끝나야 다음 실험이 자리를 받는다. */
  private void limitLockWait() {
    jdbc.sql("SET LOCAL lock_timeout = '10s'").update();
  }

  /** 이 실험의 행만 지운다. 이미 없으면 아무 일도 하지 않는다. */
  void delete(UUID runId) {
    transaction.executeWithoutResult(
        status -> {
          limitLockWait();
          jdbc.sql("DELETE FROM payment WHERE run_id = ?").param(runId).update();
          jdbc.sql("DELETE FROM seat_hold WHERE run_id = ?").param(runId).update();
          jdbc.sql("DELETE FROM seat WHERE run_id = ?").param(runId).update();
        });
  }
}
