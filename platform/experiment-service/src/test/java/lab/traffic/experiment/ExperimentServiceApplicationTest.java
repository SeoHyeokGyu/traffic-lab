package lab.traffic.experiment;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** 실제 PostgreSQL 로 컨텍스트가 뜨고 Flyway 가 테이블을 만드는지 본다. 로컬에서 Docker 가 없으면 건너뛴다(DockerCheck). */
@Testcontainers
@EnabledIf("lab.traffic.experiment.DockerCheck#enabled")
@SpringBootTest(
    properties = {
      // application.yml 의 Config Server import 는 필수라 optional 로 바꿔야 Config Server 없이 뜬다.
      "CONFIG_SERVER_IMPORT=optional:configserver:",
      "spring.cloud.config.enabled=false",
      "eureka.client.enabled=false",
      "experiment.load-runner-url=http://127.0.0.1:1"
    })
class ExperimentServiceApplicationTest {

  @Container @ServiceConnection
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:18.7-alpine");

  @Autowired JdbcClient jdbc;
  @Autowired ExperimentOrchestrator orchestrator;

  @Test
  void startsWithPlatformDbSchema() {
    assertThat(jdbc.sql("select count(*) from run_state_transition").query(Long.class).single())
        .isZero();
    assertThat(orchestrator.listRuns(RunFilter.NONE, 0).getTotal()).isZero();
  }
}
