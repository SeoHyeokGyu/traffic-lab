package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.EndReason;
import lab.traffic.contract.model.LoadMode;
import lab.traffic.contract.model.LoadSettings;
import lab.traffic.contract.model.LoadShape;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.StrategySelection;
import lab.traffic.experiment.RunStore.RunTransition;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.json.JsonMapper;

/** Flyway 마이그레이션과 JdbcRunStore 를 실제 PostgreSQL 에 돌린다. 로컬에서 Docker 가 없으면 건너뛴다(DockerCheck). */
@Testcontainers
@EnabledIf("lab.traffic.experiment.DockerCheck#enabled")
class JdbcRunStoreTest {

  @Container
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7-alpine");

  private static JdbcRunStore store;

  @BeforeAll
  static void migrate() {
    var dataSource =
        new DriverManagerDataSource(
            POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    Flyway.configure().dataSource(dataSource).load().migrate();
    store =
        new JdbcRunStore(
            JdbcClient.create(dataSource),
            JsonMapper.builder().build(),
            new DataSourceTransactionManager(dataSource));
  }

  @Test
  void savesRunDetailAndTransitions() {
    RunDetail detail = run();
    OffsetDateTime now = OffsetDateTime.now().truncatedTo(ChronoUnit.MICROS);
    store.save(detail);
    store.recordTransition(new RunTransition(detail.getRunId(), null, RunState.QUEUED, now, null));

    detail.setState(RunState.CANCELLED);
    detail.setEndReason(new EndReason(EndReason.CodeEnum.CANCELLED_BY_USER).message("취소"));
    store.save(detail);
    store.recordTransition(
        new RunTransition(
            detail.getRunId(), RunState.QUEUED, RunState.CANCELLED, now, detail.getEndReason()));

    RunDetail loaded =
        store.findAll().stream()
            .filter(r -> r.getRunId().equals(detail.getRunId()))
            .findFirst()
            .orElseThrow();
    assertThat(loaded.getState()).isEqualTo(RunState.CANCELLED);
    assertThat(loaded.getEndReason().getCode()).isEqualTo(EndReason.CodeEnum.CANCELLED_BY_USER);
    assertThat(loaded.getSettings().getLoad().getHoldSeconds()).isEqualTo(10);
    assertThat(store.findTransitions(detail.getRunId()))
        .extracting(RunTransition::from, RunTransition::to)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(null, RunState.QUEUED),
            org.assertj.core.groups.Tuple.tuple(RunState.QUEUED, RunState.CANCELLED));
    assertThat(store.findTransitions(detail.getRunId()).getLast().reason().getMessage())
        .isEqualTo("취소");
  }

  @Test
  void saveWithTransitionRollsBackDetailWhenTransitionFails() {
    RunDetail detail = run();
    // 없는 실험을 가리키는 전이는 외래 키 때문에 실패한다.
    RunTransition orphan =
        new RunTransition(UUID.randomUUID(), null, RunState.QUEUED, OffsetDateTime.now(), null);

    assertThatThrownBy(() -> store.saveWithTransition(detail, orphan))
        .isInstanceOf(RuntimeException.class);

    assertThat(store.findAll()).noneMatch(r -> r.getRunId().equals(detail.getRunId()));
  }

  @Test
  void saveWithTransitionStoresBoth() {
    RunDetail detail = run();

    store.saveWithTransition(
        detail,
        new RunTransition(detail.getRunId(), null, RunState.QUEUED, OffsetDateTime.now(), null));

    assertThat(store.findAll()).anyMatch(r -> r.getRunId().equals(detail.getRunId()));
    assertThat(store.findTransitions(detail.getRunId())).hasSize(1);
  }

  @Test
  void deleteRemovesRunAndTransitions() {
    RunDetail detail = run();
    store.save(detail);
    store.recordTransition(
        new RunTransition(detail.getRunId(), null, RunState.QUEUED, OffsetDateTime.now(), null));

    store.delete(detail.getRunId());

    assertThat(store.findAll()).noneMatch(r -> r.getRunId().equals(detail.getRunId()));
    assertThat(store.findTransitions(detail.getRunId())).isEmpty();
  }

  private static RunDetail run() {
    return new RunDetail(
        UUID.randomUUID(),
        UUID.randomUUID(),
        "ticketing",
        new StrategySelection("seat-hold", "no-lock"),
        RunState.QUEUED,
        "operator",
        OffsetDateTime.now(),
        new RunSettings(
            "2026-12-05.2",
            new StrategySelection("seat-hold", "no-lock"),
            Map.of("seatCount", 100),
            new LoadSettings(LoadMode.FIXED_RATE, LoadShape.RAMP_HOLD, 10, 0, 10)),
        "2026-12-05.2");
  }
}
