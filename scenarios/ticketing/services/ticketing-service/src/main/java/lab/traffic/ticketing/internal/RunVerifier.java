package lab.traffic.ticketing.internal;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import lab.traffic.contract.model.Manifest;
import lab.traffic.contract.model.Mismatch;
import lab.traffic.contract.model.VerificationCheckDefinition;
import lab.traffic.contract.model.VerificationCheckResult;
import lab.traffic.contract.model.VerifyResult;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** 정합성 검증(data-model.md §2.5). 이 실험의 전략에 해당하는 검증식만 계산한다. */
@Component
class RunVerifier {

  /** 계약의 불일치 예시 상한(100)을 좌석 · 점유 목록 둘과 한 줄짜리 검증식 둘이 나눠 쓴다. */
  static final int SAMPLES_PER_LIST = 49;

  private static final int PEOPLE_PER_SAMPLE = 5;
  private static final Duration MONITOR_LIMIT = Duration.ofSeconds(5);

  private record Check(VerificationCheckResult result, List<Mismatch> samples) {

    boolean hasMore() {
      return result.getMismatchCount() > samples.size() && samples.size() == SAMPLES_PER_LIST;
    }
  }

  private final Manifest manifest;
  private final JdbcClient jdbc;
  private final TransactionTemplate snapshot;

  RunVerifier(Manifest manifest, JdbcClient jdbc, PlatformTransactionManager transactionManager) {
    this.manifest = manifest;
    this.jdbc = jdbc;
    this.snapshot = new TransactionTemplate(transactionManager);
    // 검증식끼리 같은 순간을 봐야 한다. 만료 작업은 검증 중에도 돈다.
    snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    snapshot.setReadOnly(true);
  }

  VerifyResult verify(Run run) {
    // 마지막 요청이 커밋하고 응답 수까지 센 뒤에 비교한다.
    run.closeToRequests();
    // 만료 작업의 한 주기 안에 있는 점유는 아직 남아 있을 수 있다. 기준 시각을 먼저 정하고 그 뒤에 시작한 작업이 한 번 끝나기를 기다리면, 남은 것은
    // 만료 작업이 놓친 것뿐이다. 여기서 직접 만료시키지는 않는다. 그러면 멈춘 만료 작업이 가려진다.
    OffsetDateTime staleBefore = now().minus(RunMonitor.INTERVAL);
    run.monitor().awaitNextPass(MONITOR_LIMIT);
    List<Check> checks =
        snapshot.execute(
            status ->
                manifest.getVerificationChecks().stream()
                    .filter(definition -> run.plan().isCoveredBy(definition.getAppliesTo()))
                    .map(definition -> check(definition, run, staleBefore))
                    .toList());

    List<Mismatch> mismatches = new ArrayList<>();
    checks.forEach(check -> mismatches.addAll(check.samples()));
    return new VerifyResult(
        checks.stream().allMatch(check -> check.result().getPassed()),
        checks.stream().map(Check::result).toList(),
        mismatches,
        checks.stream().anyMatch(Check::hasMore));
  }

  private Check check(VerificationCheckDefinition definition, Run run, OffsetDateTime staleBefore) {
    String id = definition.getId();
    return switch (id) {
      case "noDoubleSale" -> noDoubleSale(id, run);
      case "confirmedEqualsPaid" ->
          equal(
              id,
              "확정된 좌석",
              count("SELECT count(*) FROM seat WHERE run_id = ? AND status = 'SOLD'", run),
              "결제",
              count("SELECT count(*) FROM payment WHERE run_id = ?", run));
      case "noStaleHold" -> noStaleHold(id, run, staleBefore);
      // 응답 수는 이 서비스가 201 로 답하기로 한 횟수다. 계약의 verify 는 부하 쪽 집계를 넘겨주지 않는다. 그래서 응답이 부하 생성기에
      // 닿지 못한 경우(타임아웃, 끊긴 연결)는 여기서 드러나지 않고, 커밋됐는데 응답하지 못한 점유나 응답했는데 기록되지 않은 점유만 잡는다.
      case "holdResponsesRecorded" ->
          equal(
              id,
              "점유 성공 응답",
              run.holdResponses(),
              "기록된 점유",
              count("SELECT count(*) FROM seat_hold WHERE run_id = ?", run));
      default -> throw new IllegalStateException("구현하지 않은 검증식이다: " + id);
    };
  }

  private Check noDoubleSale(String id, Run run) {
    long seats =
        count(
            """
            SELECT count(*) FROM (
              SELECT 1 FROM seat_hold WHERE run_id = ? AND status = 'PAID'
              GROUP BY seat_id HAVING count(*) > 1) AS twice
            """,
            run);
    List<Mismatch> samples =
        jdbc.sql(
                """
                SELECT seat_id, count(*) AS paid,
                       array_to_string((array_agg(user_id ORDER BY paid_at))[1:?], ', ') AS people
                FROM seat_hold WHERE run_id = ? AND status = 'PAID'
                GROUP BY seat_id HAVING count(*) > 1
                ORDER BY count(*) DESC, seat_id LIMIT ?
                """)
            .params(PEOPLE_PER_SAMPLE, run.id(), SAMPLES_PER_LIST)
            .query(
                (rs, row) ->
                    new Mismatch(
                        id,
                        "좌석 %s: 확정 %d건 (%s%s)"
                            .formatted(
                                rs.getString("seat_id"),
                                rs.getLong("paid"),
                                rs.getString("people"),
                                rs.getLong("paid") > PEOPLE_PER_SAMPLE ? ", ..." : "")))
            .list();
    return new Check(zeroExpected(id, seats), samples);
  }

  private Check noStaleHold(String id, Run run, OffsetDateTime staleBefore) {
    long holds =
        jdbc.sql(
                """
                SELECT count(*) FROM seat_hold
                WHERE run_id = ? AND status = 'HELD' AND expires_at < ?
                """)
            .params(run.id(), staleBefore)
            .query(Long.class)
            .single();
    List<Mismatch> samples =
        jdbc.sql(
                """
                SELECT seat_id, user_id, expires_at FROM seat_hold
                WHERE run_id = ? AND status = 'HELD' AND expires_at < ?
                ORDER BY expires_at LIMIT ?
                """)
            .params(run.id(), staleBefore, SAMPLES_PER_LIST)
            .query(
                (rs, row) ->
                    new Mismatch(
                        id,
                        "좌석 %s: %s 의 점유가 %s 에 만료됐는데 남아 있다"
                            .formatted(
                                rs.getString("seat_id"),
                                rs.getString("user_id"),
                                rs.getObject("expires_at", OffsetDateTime.class))))
            .list();
    return new Check(zeroExpected(id, holds), samples);
  }

  private static Check equal(
      String id, String expectedName, long expected, String actualName, long actual) {
    VerificationCheckResult result =
        new VerificationCheckResult(
                id, expected == actual, Math.toIntExact(Math.abs(expected - actual)))
            .expected(String.valueOf(expected))
            .actual(String.valueOf(actual));
    List<Mismatch> samples =
        expected == actual
            ? List.of()
            : List.of(
                new Mismatch(
                    id, "%s %d건, %s %d건".formatted(expectedName, expected, actualName, actual)));
    return new Check(result, samples);
  }

  private static VerificationCheckResult zeroExpected(String id, long mismatches) {
    return new VerificationCheckResult(id, mismatches == 0, Math.toIntExact(mismatches))
        .expected("0")
        .actual(String.valueOf(mismatches));
  }

  private long count(String sql, Run run) {
    return jdbc.sql(sql).param(run.id()).query(Long.class).single();
  }

  private OffsetDateTime now() {
    return jdbc.sql("SELECT clock_timestamp()").query(OffsetDateTime.class).single();
  }
}
