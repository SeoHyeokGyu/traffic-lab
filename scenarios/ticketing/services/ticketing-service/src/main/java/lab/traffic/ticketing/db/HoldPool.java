package lab.traffic.ticketing.db;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

/** 점유 · 결제 경로의 커넥션 풀. 실험마다 크기를 바꾼다. */
@Component
public class HoldPool {

  private final HikariDataSource dataSource;
  private final HoldPoolProperties properties;

  HoldPool(@Qualifier("hold") HikariDataSource dataSource, HoldPoolProperties properties) {
    this.dataSource = dataSource;
    this.properties = properties;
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
    try {
      // HikariDataSource 는 첫 커넥션을 빌릴 때 풀을 만든다. 그 전에는 MXBean 이 없다.
      dataSource.getConnection().close();
      if (dataSource.getMaximumPoolSize() == target
          && dataSource.getHikariPoolMXBean().getTotalConnections() == target) {
        return;
      }
      dataSource.getHikariConfigMXBean().setMaximumPoolSize(target);
      dataSource.getHikariConfigMXBean().setMinimumIdle(target);
      dataSource.getHikariPoolMXBean().softEvictConnections();
      while (opened.size() < target) {
        opened.add(dataSource.getConnection());
      }
    } catch (SQLException e) {
      throw new IllegalStateException(
          "DB 커넥션 풀을 %d개로 맞추지 못했다(%d개까지 연결): %s".formatted(target, opened.size(), rootMessage(e)),
          e);
    } finally {
      opened.forEach(HoldPool::giveBack);
    }
  }

  private static void giveBack(Connection connection) {
    try {
      connection.close();
    } catch (SQLException e) {
      throw new IllegalStateException("커넥션을 풀에 돌려주지 못했다", e);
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
