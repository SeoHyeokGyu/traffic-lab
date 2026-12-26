package lab.traffic.ticketing.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.SoftAssertions.assertSoftly;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import lab.traffic.contract.model.TaskState;
import lab.traffic.ticketing.TicketingServiceTestBase;
import lab.traffic.ticketing.db.HoldPool;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

class RunLifecycleTest extends TicketingServiceTestBase {

  @Autowired private RunLifecycle lifecycle;
  @Autowired private HoldPool holdPool;

  @Autowired
  @Qualifier("hold")
  private DataSource holdDataSource;

  private static final int HOLD_POOL_DEFAULT = 10;
  private static final int CONTROL_POOL = 3;

  @Test
  void prepareCreatesTheSeats() {
    UUID runId = prepare(settings("no-lock", Map.of("seatCount", 1030)));

    List<Map<String, Object>> last =
        jdbc.sql(
                """
                SELECT seat_id, row_label, seat_number, status, version, current_hold_id
                FROM seat WHERE run_id = ? ORDER BY length(row_label) DESC, row_label DESC, seat_number DESC
                LIMIT 1
                """)
            .param(runId)
            .query()
            .listOfRows();

    assertThat(count("seat", runId)).isEqualTo(1030);
    assertThat(last.getFirst())
        .containsEntry("seat_id", "AP-5")
        .containsEntry("row_label", "AP")
        .containsEntry("seat_number", 5)
        .containsEntry("status", "AVAILABLE")
        .containsEntry("version", 0)
        .containsEntry("current_hold_id", null);
  }

  @Test
  void prepareRemovesWhatEarlierRunsLeft() {
    UUID orphan = UUID.randomUUID();
    insertLeftovers(orphan);

    UUID runId = prepare(settings("no-lock", Map.of()));

    assertThat(count("seat", orphan)).isZero();
    assertThat(count("seat_hold", orphan)).isZero();
    assertThat(count("payment", orphan)).isZero();
    assertThat(count("seat", runId)).isEqualTo(30);
  }

  @Test
  void repeatedPrepareReturnsTheCurrentStateAndAnotherRunIsRejected() {
    UUID runId = prepare(settings("no-lock", Map.of()));
    Object startedAt = get(runId, "prepare").body().get("startedAt");

    var again = startPrepare(runId, settings("no-lock", Map.of()));

    assertThat(again.code()).isEqualTo(202);
    assertThat(again.body())
        .containsEntry("state", "SUCCEEDED")
        .containsEntry("startedAt", startedAt);
    assertThat(post(UUID.randomUUID(), "prepare", settings("no-lock", Map.of())).code())
        .isEqualTo(409);
  }

  @Test
  void prepareAppliesTheValidateRules() {
    UUID runId = UUID.randomUUID();
    var settings = settings("redis-lock", Map.of());

    var rejected = post(runId, "prepare", settings);
    var validation =
        exchange(client -> client.post().uri("/internal/scenario/validate").body(settings));

    assertThat(rejected.code()).isEqualTo(400);
    assertThat(rejected.body().get("detail").toString()).contains("아직 구현하지 않은 전략");
    assertThat(validation.code()).isEqualTo(200);
    assertThat(validation.body()).containsEntry("valid", false);
    assertThat(validation.body().get("errors")).isEqualTo(rejected.body().get("errors"));
    // 거절된 실험은 자리를 차지하지 않고, 뒤따르는 reset 은 그대로 끝난다.
    reset(runId);
    prepare(settings("no-lock", Map.of()));
  }

  @Test
  void resetDeletesTheRunAndLetsTheNextOneIn() {
    UUID runId = prepare(settings("no-lock", Map.of()));
    insertLeftovers(runId);

    reset(runId);

    assertThat(count("seat", runId)).isZero();
    assertThat(count("seat_hold", runId)).isZero();
    assertThat(count("payment", runId)).isZero();
    assertThat(get(runId, "status").code()).isEqualTo(404);
    // 두 번 불러도 같다. 정리한 실험을 늦게 도착한 prepare 가 되살리지 않는다.
    reset(runId);
    assertThat(post(runId, "prepare", settings("no-lock", Map.of())).code()).isEqualTo(409);
    prepare(settings("no-lock", Map.of()));
  }

  @Test
  void resetOfAnUnknownRunDeletesOnlyItsRows() {
    UUID active = prepare(settings("no-lock", Map.of()));
    UUID unknown = UUID.randomUUID();
    insertLeftovers(unknown);

    reset(unknown);

    assertThat(count("seat", unknown)).isZero();
    assertThat(count("seat", active)).isEqualTo(30);
    assertThat(get(active, "status").body()).containsEntry("endConditionMet", false);
  }

  /** 다른 세션이 테이블을 잡아 준비가 도중에 멈춘 사이에 reset 이 온다. */
  @RepeatedTest(20)
  void resetDuringPrepareLeavesNoSeats() throws SQLException {
    UUID runId = UUID.randomUUID();
    Run run;
    try (Connection blocker = openConnection()) {
      blocker.setAutoCommit(false);
      blocker.createStatement().execute("LOCK TABLE seat IN ACCESS SHARE MODE");
      assertThat(startPrepare(runId, settings("no-lock", Map.of("seatCount", 5000))).code())
          .isEqualTo(202);
      await("prepare 가 테이블 락을 기다림", this::truncateIsWaiting);

      run = lifecycle.requireCurrent(runId);
      assertThat(post(runId, "reset", null).body()).containsEntry("state", "RUNNING");
      assertThat(get(runId, "prepare").body()).containsEntry("state", "RUNNING");
      blocker.rollback();
    }

    assertThat(awaitTask(runId, "reset")).containsEntry("state", "SUCCEEDED");
    // 준비를 끝까지 기다렸다가 지운 것이 아니라 도중에 그만뒀다.
    assertThat(run.prepare().status().getState()).isEqualTo(TaskState.FAILED);
    assertThat(run.prepare().status().getMessage()).contains("취소했다");
    assertThat(count("seat", runId)).isZero();
    prepare(settings("no-lock", Map.of()));
  }

  /** 정리에 실패한 실험은 자리를 내주고, 남은 행은 다음 prepare 가 지운다. */
  @Test
  void nextRunCanPrepareAfterAFailedReset() throws SQLException {
    UUID failed = prepare(settings("no-lock", Map.of("dbPoolSize", 4)));
    try (Connection blocker = openConnection()) {
      blocker.setAutoCommit(false);
      blocker.createStatement().execute("SELECT 1 FROM seat FOR UPDATE");

      post(failed, "reset", null);

      assertThat(awaitTask(failed, "reset")).containsEntry("state", "FAILED");
      blocker.rollback();
    }
    assertThat(count("seat", failed)).isEqualTo(30);
    // 데이터를 못 지워도 풀은 기본 크기로 돌아간다.
    await("풀 복원", () -> connections() == HOLD_POOL_DEFAULT + CONTROL_POOL);

    UUID next = prepare(settings("no-lock", Map.of()));

    assertThat(count("seat", failed)).isZero();
    assertThat(count("seat", next)).isEqualTo(30);
  }

  /** 기억하는 정리 기록(최근 16개)에서 밀려나도 현재 실험의 정리 실패는 잊지 않는다. */
  @Test
  void failedResetOfTheCurrentRunSurvivesManyOtherResets() throws SQLException {
    UUID failed = failResetThenResetManyOthers();

    // 다음 실험이 자리를 받기 전에 본다. 받은 뒤에는 현재 실험이 아니라서 기록이 없으면 모르는 실험으로 답한다.
    Response status = get(failed, "reset");
    Response latePrepare = post(failed, "prepare", settings("no-lock", Map.of()));
    UUID next = UUID.randomUUID();
    Response nextPrepare = startPrepare(next, settings("no-lock", Map.of()));

    assertSoftly(
        softly -> {
          softly.assertThat(status.body()).containsEntry("state", "FAILED");
          softly.assertThat(latePrepare.code()).isEqualTo(409);
          softly.assertThat(nextPrepare.code()).isEqualTo(202);
        });
    assertThat(awaitTask(next, "prepare")).containsEntry("state", "SUCCEEDED");
    assertThat(count("seat", failed)).isZero();
  }

  /** 위 테스트와 나눈다. 여기서 reset 이 새로 시작되면 밀려난 기록이 다시 생겨 다음 prepare 가 막히는 증상을 가린다. */
  @Test
  void repeatedResetOfTheCurrentRunDoesNotStartAgainAfterManyOtherResets() throws SQLException {
    UUID failed = failResetThenResetManyOthers();
    Object startedAt = get(failed, "reset").body().get("startedAt");

    Response again = post(failed, "reset", null);

    assertThat(again.code()).isEqualTo(202);
    assertThat(startedAt).isNotNull();
    assertThat(again.body()).containsEntry("state", "FAILED").containsEntry("startedAt", startedAt);
    assertThat(count("seat", failed)).isEqualTo(30);
    prepare(settings("no-lock", Map.of()));
  }

  private UUID failResetThenResetManyOthers() throws SQLException {
    UUID failed = prepare(settings("no-lock", Map.of()));
    try (Connection blocker = openConnection()) {
      blocker.setAutoCommit(false);
      blocker.createStatement().execute("SELECT 1 FROM seat FOR UPDATE");
      post(failed, "reset", null);
      assertThat(awaitTask(failed, "reset")).containsEntry("state", "FAILED");
      blocker.rollback();
    }
    for (int i = 0; i < 17; i++) {
      reset(UUID.randomUUID());
    }
    return failed;
  }

  /** 준비의 어느 지점에 reset 이 닿든 좌석이 남지 않는다. */
  @RepeatedTest(20)
  void resetAtAnyPointOfPrepareLeavesNoSeats() {
    UUID runId = UUID.randomUUID();
    startPrepare(runId, settings("no-lock", Map.of("seatCount", 20_000)));
    sleep((long) (Math.random() * 150));

    reset(runId);

    assertThat(count("seat", runId)).isZero();
  }

  @Test
  void poolSizeFollowsTheRunAndReturnsToTheDefault() {
    prepareWithPool(17);
    prepareWithPool(4);
    prepareWithPool(null);
  }

  private void prepareWithPool(Integer size) {
    UUID runId = prepare(settings("no-lock", size == null ? Map.of() : Map.of("dbPoolSize", size)));

    int expected = size == null ? HOLD_POOL_DEFAULT : size;
    awaitHoldPool(expected);
    // 풀이 말하는 수가 아니라 PostgreSQL 이 보는 연결 수도 맞는지 본다. 비운 커넥션은 조금 뒤에 닫힌다.
    await("연결 수 " + (expected + CONTROL_POOL), () -> connections() == expected + CONTROL_POOL);

    reset(runId);
    awaitHoldPool(HOLD_POOL_DEFAULT);
  }

  /** HikariCP 는 지표 값을 1초 동안 다시 쓴다. */
  private void awaitHoldPool(int size) {
    await("hold 풀 " + size, () -> poolMetric("hikaricp_connections", "hold") == size);
  }

  @Test
  void prepareFailsWhenTheDatabaseCannotGiveThatManyConnections() {
    UUID runId = UUID.randomUUID();
    startPrepare(runId, settings("no-lock", Map.of("dbPoolSize", 100)));

    var status = awaitTask(runId, "prepare");

    assertThat(status).containsEntry("state", "FAILED");
    assertThat(status.get("message").toString()).contains("100개로 맞추지 못했다");
    // 실패한 준비가 받아 둔 커넥션을 쥐고 있지 않는다. 정리하기 전에도 그렇다.
    await("풀이 기본 크기로 돌아감", () -> connections() == HOLD_POOL_DEFAULT + CONTROL_POOL);
    // 실패한 준비는 자리를 내준다.
    UUID next = prepare(settings("no-lock", Map.of()));
    assertThat(count("seat", next)).isEqualTo(30);
    reset(runId);
    assertThat(count("seat", next)).isEqualTo(30);
  }

  /** 연결 실패 직후에는 HikariCP 의 재시도 간격이 커넥션 대기 시간보다 길 수 있다. */
  @RepeatedTest(20)
  void poolCanBeResizedAgainRightAfterAFailure(RepetitionInfo repetition) {
    assertThatThrownBy(() -> holdPool.resize(100)).isInstanceOf(IllegalStateException.class);
    sleep(repetition.getCurrentRepetition() * 50L);

    holdPool.resize(12);
    await("연결 수", () -> connections() == 12 + CONTROL_POOL);
    holdPool.resize(null);
  }

  @Test
  void healthStaysUpWhileTheHoldPoolIsExhausted() throws SQLException {
    prepare(settings("no-lock", Map.of("dbPoolSize", 1)));

    try (Connection only = holdDataSource.getConnection()) {
      assertThat(only.isValid(1)).isTrue();
      assertThat(management("/actuator/health")).contains("\"UP\"");
    }
  }

  @Test
  void prepareRejectsALoadWithoutRequiredFields() {
    var settings = settings("no-lock", Map.of());
    settings.getLoad().setMode(null);

    assertThat(post(UUID.randomUUID(), "prepare", settings).code()).isEqualTo(400);
  }

  private boolean truncateIsWaiting() {
    return jdbc.sql(
                """
            SELECT count(*) FROM pg_stat_activity
            WHERE wait_event_type = 'Lock' AND query LIKE 'TRUNCATE%'
            """)
            .query(Long.class)
            .single()
        == 1;
  }

  private long connections() {
    return jdbc.sql(
            """
            SELECT count(*) FROM pg_stat_activity
            WHERE backend_type = 'client backend' AND datname = current_database()
            """)
        .query(Long.class)
        .single();
  }

  private double poolMetric(String name, String pool) {
    return management("/actuator/prometheus")
        .lines()
        .filter(line -> line.startsWith(name + "{") && line.contains("pool=\"" + pool + "\""))
        .mapToDouble(line -> Double.parseDouble(line.substring(line.lastIndexOf(' ') + 1)))
        .findFirst()
        .orElseThrow();
  }

  private void insertLeftovers(UUID runId) {
    UUID holdId = UUID.randomUUID();
    jdbc.sql(
            """
            INSERT INTO seat (run_id, seat_id, row_label, seat_number, status, version, updated_at)
            VALUES (?, 'ZZZ-1', 'ZZZ', 1, 'SOLD', 1, now())
            """)
        .param(runId)
        .update();
    jdbc.sql(
            """
            INSERT INTO seat_hold (hold_id, run_id, seat_id, user_id, status, held_at, expires_at)
            VALUES (?, ?, 'ZZZ-1', 'u-1', 'PAID', now(), now())
            """)
        .params(holdId, runId)
        .update();
    jdbc.sql("INSERT INTO payment VALUES (?, ?, ?, 'u-1', now())")
        .params(UUID.randomUUID(), runId, holdId)
        .update();
  }
}
