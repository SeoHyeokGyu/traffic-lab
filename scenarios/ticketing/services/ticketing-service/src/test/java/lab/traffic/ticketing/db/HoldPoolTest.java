package lab.traffic.ticketing.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.zaxxer.hikari.HikariConfigMXBean;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** 커넥션을 닫다가 실패하는 경우. 실제 DB 로는 만들기 어려워 목으로 본다. */
class HoldPoolTest {

  private static final int DEFAULT_SIZE = 10;

  private final HikariDataSource dataSource = mock(HikariDataSource.class);
  private final HikariPoolMXBean pool = mock(HikariPoolMXBean.class);
  private final HikariConfigMXBean config = mock(HikariConfigMXBean.class);

  @Test
  void closeAllClosesEveryConnectionAndThrowsTheFirstFailure() throws SQLException {
    SQLException first = new SQLException("first");
    RuntimeException second = new IllegalArgumentException("second");
    Connection a = failingToClose(first);
    Connection b = mock(Connection.class);
    Connection c = failingToClose(second);
    Connection d = mock(Connection.class);

    Throwable thrown = catchThrowable(() -> HoldPool.closeAll(List.of(a, b, c, d)));

    assertThat(thrown).isInstanceOf(IllegalStateException.class).hasCause(first);
    assertThat(thrown.getSuppressed()).containsExactly(second);
    for (Connection connection : List.of(a, b, c, d)) {
      verify(connection).close();
    }
  }

  @Test
  void resizeKeepsTheOriginalFailureWhenClosingAlsoFails() throws SQLException {
    SQLException refused = new SQLException("too many clients");
    SQLException broken = new SQLException("broken");
    Connection a = failingToClose(broken);
    Connection b = mock(Connection.class);
    HoldPool holdPool = holdPoolWithOpenConnections(3);
    when(dataSource.getConnection()).thenReturn(mock(Connection.class), a, b).thenThrow(refused);

    Throwable thrown = catchThrowable(() -> holdPool.resize(3));

    assertThat(thrown).hasMessageContaining("3개로 맞추지 못했다").hasCause(refused);
    assertThat(thrown.getSuppressed()).hasSize(1);
    assertThat(thrown.getSuppressed()[0]).hasCause(broken);
    // 상한을 먼저 되돌리고 나서 돌려준다. 거꾸로 하면 돌려준 자리를 풀이 다시 채운다.
    var order = inOrder(config, a, b);
    order.verify(config).setMaximumPoolSize(DEFAULT_SIZE);
    order.verify(a).close();
    order.verify(b).close();
  }

  @Test
  void resizeReportsAFailureToGiveConnectionsBack() throws SQLException {
    SQLException broken = new SQLException("broken");
    Connection a = failingToClose(broken);
    Connection b = mock(Connection.class);
    HoldPool holdPool = holdPoolWithOpenConnections(2);
    when(dataSource.getConnection()).thenReturn(mock(Connection.class), a, b);

    assertThatThrownBy(() -> holdPool.resize(2))
        .isInstanceOf(IllegalStateException.class)
        .hasCause(broken);
    verify(b).close();
  }

  @Test
  void probeKeepsTheOriginalFailureWhenClosingAlsoFails() throws SQLException {
    SQLException refused = new SQLException("too many clients");
    SQLException broken = new SQLException("broken");
    Connection a = failingToClose(broken);
    Connection b = mock(Connection.class);
    HoldPool holdPool = holdPoolWithOpenConnections(0);
    when(dataSource.getConnection()).thenReturn(mock(Connection.class));
    when(dataSource.getJdbcUrl()).thenReturn("jdbc:hold-pool-test:");
    when(dataSource.getUsername()).thenReturn("user");
    when(dataSource.getPassword()).thenReturn("password");
    when(dataSource.getDataSourceProperties()).thenReturn(new Properties());
    Driver driver = mock(Driver.class);
    when(driver.connect(anyString(), any())).thenReturn(a, b).thenThrow(refused);

    DriverManager.registerDriver(driver);
    Throwable thrown;
    try {
      thrown = catchThrowable(() -> holdPool.resize(3));
    } finally {
      DriverManager.deregisterDriver(driver);
    }

    assertThat(thrown).hasMessageContaining("3개로 맞추지 못했다").hasCause(refused);
    assertThat(refused.getSuppressed()).hasSize(1);
    assertThat(refused.getSuppressed()[0]).hasCause(broken);
    verify(b).close();
  }

  private HoldPool holdPoolWithOpenConnections(int open) {
    when(dataSource.getHikariPoolMXBean()).thenReturn(pool);
    when(dataSource.getHikariConfigMXBean()).thenReturn(config);
    when(pool.getTotalConnections()).thenReturn(open);
    return new HoldPool(dataSource, new HoldPoolProperties(DEFAULT_SIZE, Duration.ofSeconds(2)));
  }

  private static Connection failingToClose(Exception failure) throws SQLException {
    Connection connection = mock(Connection.class);
    doThrow(failure).when(connection).close();
    return connection;
  }
}
