package lab.traffic.ticketing.db;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import lab.traffic.ticketing.TicketingServiceTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;

/** 서비스가 여는 커넥션은 모두 응답 없는 DB 를 끝없이 기다리지 않는다. */
class SocketTimeoutTest extends TicketingServiceTestBase {

  private static final int SOCKET_TIMEOUT_MILLIS = 60_000;

  @Autowired private DataSource controlDataSource;

  @Autowired
  @Qualifier("hold")
  private DataSource holdDataSource;

  @Autowired private HoldPool holdPool;

  @Test
  void controlPoolConnectionsHaveASocketTimeout() throws SQLException {
    assertSocketTimeout(controlDataSource.getConnection());
  }

  @Test
  void holdPoolConnectionsHaveASocketTimeout() throws SQLException {
    assertSocketTimeout(holdDataSource.getConnection());
  }

  @Test
  void connectionsOpenedOutsideThePoolHaveASocketTimeout() throws SQLException {
    assertSocketTimeout(holdPool.connectOutsidePool());
  }

  private static void assertSocketTimeout(Connection opened) throws SQLException {
    try (Connection connection = opened) {
      assertThat(connection.getNetworkTimeout()).isEqualTo(SOCKET_TIMEOUT_MILLIS);
    }
  }
}
