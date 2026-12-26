package lab.traffic.ticketing.db;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 점유 · 결제 경로의 커넥션 풀. 실험마다 크기를 바꾼다. */
@Component
public class HoldPool {

  /** HikariCP 는 연결에 실패하면 간격을 늘려 가며 다시 시도한다. 그 간격이 커넥션 대기 시간보다 길 수 있어 한 번 실패했다고 그만두지 않는다. */
  private static final Duration FILL_LIMIT = Duration.ofSeconds(6);

  /** try-with-resources 로 돌려준다. finally 와 달리 닫다가 난 예외가 원래 예외를 가리지 않고 suppressed 로 붙는다. */
  private interface Borrowed extends AutoCloseable {
    @Override
    void close();
  }

  private final HikariDataSource dataSource;
  private final HoldPoolProperties properties;
  private final JdbcClient jdbc;
  private final TransactionTemplate transaction;

  HoldPool(@Qualifier("hold") HikariDataSource dataSource, HoldPoolProperties properties) {
    this.dataSource = dataSource;
    this.properties = properties;
    this.jdbc = JdbcClient.create(dataSource);
    this.transaction = new TransactionTemplate(new JdbcTransactionManager(dataSource));
  }

  public JdbcClient jdbc() {
    return jdbc;
  }

  public TransactionTemplate transaction() {
    return transaction;
  }

  /**
   * 풀을 {@code size} 개(null 이면 기본값)로 맞추고 실제로 다 연결될 때까지 기다린다. 요청이 없을 때만 부른다.
   *
   * <p>HikariCP 는 상한을 낮춰도 이미 연 커넥션을 닫지 않으므로 모두 비우고 다시 채운다. DB 가 그만큼 받아 주지 않으면 설정보다 작은 풀로 조용히 측정되지
   * 않게 예외를 던진다.
   */
  public void resize(Integer size) {
    int target = size == null ? properties.defaultSize() : size;
    List<Connection> opened = new ArrayList<>(target);
    try (Borrowed borrowed = () -> closeAll(opened)) {
      fill(target, opened);
    }
  }

  private void fill(int target, List<Connection> opened) {
    try {
      // HikariDataSource 는 첫 커넥션을 빌릴 때 풀을 만든다. 그 전에는 MXBean 이 없다.
      dataSource.getConnection().close();
      if (dataSource.getMaximumPoolSize() == target
          && dataSource.getHikariPoolMXBean().getTotalConnections() == target) {
        return;
      }
      probe(target - dataSource.getHikariPoolMXBean().getTotalConnections());
      setLimit(target);
      long deadline = System.nanoTime() + FILL_LIMIT.toNanos();
      while (opened.size() < target) {
        opened.add(connect(deadline));
      }
    } catch (SQLException e) {
      // 큰 상한을 남기면 받아 둔 커넥션을 쥔 채 계속 더 열려고 해서, 같은 DB 를 쓰는 다른 서비스가 연결하지 못한다.
      setLimit(properties.defaultSize());
      throw new IllegalStateException(
          "DB 커넥션 풀을 %d개로 맞추지 못했다: %s".formatted(target, rootMessage(e)), e);
    }
  }

  /**
   * 더 필요한 만큼 DB 가 받아 주는지 풀 밖에서 먼저 열어 본다. 풀이 열다가 실패하면 HikariCP 가 재시도 간격을 초 단위로 늘리고, 그 간격이 남아 다음 실험의
   * 준비까지 실패한다. 여기서 실패하면 풀은 커지지 않는다.
   */
  private void probe(int extra) throws SQLException {
    List<Connection> probes = new ArrayList<>();
    try (Borrowed borrowed = () -> closeAll(probes)) {
      while (probes.size() < extra) {
        probes.add(connectOutsidePool());
      }
    }
  }

  /** 풀이 여는 커넥션과 같은 드라이버 속성(소켓 제한 시간)을 쓴다. */
  Connection connectOutsidePool() throws SQLException {
    Properties driverProperties = new Properties();
    driverProperties.putAll(dataSource.getDataSourceProperties());
    driverProperties.setProperty("user", dataSource.getUsername());
    driverProperties.setProperty("password", dataSource.getPassword());
    return DriverManager.getConnection(dataSource.getJdbcUrl(), driverProperties);
  }

  private void setLimit(int size) {
    dataSource.getHikariConfigMXBean().setMaximumPoolSize(size);
    dataSource.getHikariConfigMXBean().setMinimumIdle(size);
    // 빌려 간 커넥션은 돌려줄 때 닫힌다.
    if (dataSource.getHikariPoolMXBean() != null) {
      dataSource.getHikariPoolMXBean().softEvictConnections();
    }
  }

  private Connection connect(long deadline) throws SQLException {
    while (true) {
      try {
        return dataSource.getConnection();
      } catch (SQLTransientConnectionException e) {
        if (System.nanoTime() >= deadline) {
          throw e;
        }
      }
    }
  }

  /** 하나를 닫다가 실패해도 나머지를 모두 닫는다. 그러고 나서 첫 실패를 던지고 나머지 실패는 suppressed 로 붙인다. */
  static void closeAll(List<Connection> connections) {
    IllegalStateException failure = null;
    for (Connection connection : connections) {
      try {
        connection.close();
      } catch (SQLException | RuntimeException e) {
        if (failure == null) {
          failure = new IllegalStateException("커넥션을 닫지 못했다", e);
        } else {
          failure.addSuppressed(e);
        }
      }
    }
    if (failure != null) {
      throw failure;
    }
  }

  private static String rootMessage(Throwable e) {
    Throwable root = e;
    while (root.getCause() != null) {
      root = root.getCause();
    }
    return root.getMessage();
  }
}
