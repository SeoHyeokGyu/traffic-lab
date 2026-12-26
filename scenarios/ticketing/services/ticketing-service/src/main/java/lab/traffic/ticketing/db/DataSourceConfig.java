package lab.traffic.ticketing.db;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.boot.jdbc.health.DataSourceHealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 커넥션 풀을 둘로 나눈다. 점유 · 결제 풀을 일부러 고갈시키는 것이 실험이므로, 같은 풀을 쓰면 만료 작업과 검증까지 멈춰 {@code noStaleHold} 가 엉뚱한
 * 이유로 실패한다.
 *
 * <p>{@code control} 은 기본 DataSource 다. Flyway, health, 실험 준비 · 정리 · 만료 · 검증이 쓴다. {@code hold} 는
 * 이름으로만 주입된다.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({DataSourceProperties.class, HoldPoolProperties.class})
class DataSourceConfig {

  /** 만료 작업 하나, 준비 · 검증 · 정리 하나, health 하나. PostgreSQL 연결 상한에서 이만큼을 늘 더 쓴다. */
  static final int CONTROL_POOL_SIZE = 3;

  /**
   * DB 가 응답 없이 멈췄을 때 응답 하나를 기다리는 한도(초). pgjdbc 기본값은 끝없이 기다린다. 정상인 문장을 끊지 않게 가장 긴 것보다 넉넉히 둔다. 준비의
   * TRUNCATE 가 테이블 셋의 락을 10초씩 기다려 30초까지 걸릴 수 있다(SeatStore). 정리의 DELETE 는 행마다 락을 기다리지만, 그때는 이 서비스가
   * 쓰기를 모두 멈춘 뒤다.
   */
  private static final int SOCKET_TIMEOUT_SECONDS = 60;

  @Bean
  HikariDataSource controlDataSource(DataSourceProperties properties) {
    return pool(properties, "control", CONTROL_POOL_SIZE);
  }

  @Bean(defaultCandidate = false)
  @Qualifier("hold")
  HikariDataSource holdDataSource(DataSourceProperties properties, HoldPoolProperties hold) {
    HikariDataSource dataSource = pool(properties, "hold", hold.defaultSize());
    dataSource.setConnectionTimeout(hold.connectionTimeout().toMillis());
    dataSource.setValidationTimeout(Math.min(1000, hold.connectionTimeout().toMillis()));
    return dataSource;
  }

  /**
   * Boot 는 기본 후보가 아닌 DataSource 까지 health 에 넣는다. 그러면 점유 풀이 고갈됐을 때 서비스가 비정상으로 보이고, 확인할 때마다 측정 중인 풀에서
   * 커넥션을 하나 가져간다. 같은 이름의 빈을 두어 control 풀만 보게 한다.
   */
  @Bean
  HealthIndicator dbHealthContributor(HikariDataSource controlDataSource) {
    return new DataSourceHealthIndicator(controlDataSource);
  }

  private static HikariDataSource pool(DataSourceProperties properties, String name, int size) {
    HikariDataSource dataSource =
        properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    dataSource.setPoolName(name);
    dataSource.setMaximumPoolSize(size);
    dataSource.setMinimumIdle(size);
    dataSource.addDataSourceProperty("socketTimeout", String.valueOf(SOCKET_TIMEOUT_SECONDS));
    return dataSource;
  }
}
