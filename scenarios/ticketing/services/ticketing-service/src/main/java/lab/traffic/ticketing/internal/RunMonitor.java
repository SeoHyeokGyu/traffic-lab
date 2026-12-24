package lab.traffic.ticketing.internal;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 실험이 도는 동안 1초마다 만료된 점유를 풀고, 매진과 중복 판매 수를 DB 에서 다시 읽는다. control 풀을 쓰므로 점유 풀이 고갈돼도 돈다.
 *
 * <p>매진을 요청마다 세지 않으려는 것이기도 하다. 결제 수로 계산하면 "락 없음"에서 틀린다. 결제가 좌석보다 많을 수 있고, 늦은 점유가 판매된 좌석을 다시 점유로 덮을
 * 수도 있다.
 */
@Slf4j
final class RunMonitor {

  static final Duration INTERVAL = Duration.ofSeconds(1);

  private record ExpiredHold(UUID holdId, String seatId) {}

  private record Sales(boolean soldOut, long doubleSold) {}

  private final Run run;
  private final JdbcClient jdbc;
  private final TransactionTemplate transaction;
  private final ScheduledExecutorService scheduler;
  private volatile long started;
  private volatile long completed;

  RunMonitor(Run run, JdbcClient jdbc, TransactionTemplate transaction) {
    this.run = run;
    this.jdbc = jdbc;
    this.transaction = transaction;
    this.scheduler =
        Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("run-monitor-" + run.id()).factory());
    scheduler.scheduleAtFixedRate(
        this::pass, INTERVAL.toMillis(), INTERVAL.toMillis(), TimeUnit.MILLISECONDS);
  }

  private void pass() {
    long number = started + 1;
    started = number;
    try {
      run.metrics().seatsReleased(releaseExpired());
      Sales sales = readSales();
      run.metrics().doubleSold(sales.doubleSold());
      if (sales.soldOut()) {
        run.markSoldOut();
      }
      completed = number;
    } catch (RuntimeException e) {
      // 예외가 빠져나가면 스케줄러가 다음 주기부터 부르지 않는다.
      log.warn("run {}: monitor pass failed, retrying in {}", run.id(), INTERVAL, e);
    }
  }

  /**
   * 점유 행을 모두 잡은 뒤에 좌석 행을 잡는다. 결제와 같은 순서다. 한 문장(CTE)으로 합치면 점유와 좌석을 번갈아 잡을 수 있어, 한 좌석에 점유가 둘인 "락
   * 없음"에서 결제와 맞물려 멈춘다.
   *
   * @return 실제로 풀린 좌석 수
   */
  private int releaseExpired() {
    return transaction.execute(
        status -> {
          // 결제가 잡고 있는 점유는 건너뛴다. 결제가 이기면 만료할 것이 없고, 되돌려지면 다음 주기에 만료한다.
          List<ExpiredHold> expired =
              jdbc.sql(
                      """
                      UPDATE seat_hold SET status = 'EXPIRED', expired_at = statement_timestamp()
                      WHERE hold_id IN (
                        SELECT hold_id FROM seat_hold
                        WHERE run_id = ? AND status = 'HELD' AND expires_at <= statement_timestamp()
                        FOR UPDATE SKIP LOCKED)
                      RETURNING hold_id, seat_id
                      """)
                  .param(run.id())
                  .query(
                      (rs, row) ->
                          new ExpiredHold(
                              rs.getObject("hold_id", UUID.class), rs.getString("seat_id")))
                  .list();
          if (expired.isEmpty()) {
            return 0;
          }
          // 판매됐거나 다른 점유가 차지한 좌석은 풀지 않는다.
          return jdbc.sql(
                  """
                  UPDATE seat SET status = 'AVAILABLE', current_hold_id = NULL,
                                  version = version + 1, updated_at = statement_timestamp()
                  WHERE run_id = ? AND seat_id = ANY (?) AND status = 'HELD'
                    AND current_hold_id = ANY (?)
                  """)
              .param(run.id())
              .param(expired.stream().map(ExpiredHold::seatId).toArray(String[]::new))
              .param(expired.stream().map(ExpiredHold::holdId).toArray(UUID[]::new))
              .update();
        });
  }

  private Sales readSales() {
    return jdbc.sql(
            """
            SELECT NOT EXISTS (SELECT 1 FROM seat WHERE run_id = :runId AND status <> 'SOLD')
                     AS sold_out,
                   (SELECT count(*) FROM (
                      SELECT 1 FROM seat_hold WHERE run_id = :runId AND status = 'PAID'
                      GROUP BY seat_id HAVING count(*) > 1) AS twice) AS double_sold
            """)
        .param("runId", run.id())
        .query((rs, row) -> new Sales(rs.getBoolean("sold_out"), rs.getLong("double_sold")))
        .single();
  }

  /** 지금부터 시작한 만료 작업이 한 번 끝날 때까지 기다린다. 작업이 멈춰 있으면 limit 까지만 기다린다. */
  void awaitNextPass(Duration limit) {
    long current = started;
    Waiting.until(() -> completed > current, limit);
  }

  /** 멈추고, 돌고 있던 작업이 끝나기를 기다린다. 돌아온 뒤에는 아무것도 쓰지 않는다. */
  void stop(Duration limit) {
    scheduler.shutdown();
    if (!Waiting.until(scheduler::isTerminated, limit)) {
      throw new IllegalStateException("만료 작업이 " + limit.toSeconds() + "초 안에 끝나지 않았다");
    }
  }
}
