package lab.traffic.ticketing.hold;

import java.time.Duration;
import java.util.function.Supplier;
import lab.traffic.ticketing.db.HoldPool;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/** 부하 경로의 트랜잭션 하나. 기다리는 시간을 제한하고 락 대기 초과를 {@code LOCK_TIMEOUT} 으로 바꾼다. */
@Component
@RequiredArgsConstructor
class HoldTransaction {

  /** lock_timeout 은 락을 잡으려는 시도마다 따로 잰다. 한 문장이 여러 번 이어서 기다려도 이 여유 안에서 끝나게 한다. */
  private static final Duration STATEMENT_SLACK = Duration.ofSeconds(1);

  private final HoldPool holdPool;

  /**
   * 두 전략이 같은 문장을 보내므로 이 왕복도 양쪽에 똑같이 든다. "락 없음"도 좌석을 갱신할 때 앞선 갱신의 행 락을 기다릴 수 있어 제한이 필요하다.
   *
   * <p>커넥션을 얻지 못한 경우는 여기서 다루지 않는다. 트랜잭션을 시작하지 못한 예외로 나오며 실패(5xx)다.
   */
  <T> T execute(Duration lockWait, Supplier<T> work) {
    try {
      return holdPool
          .transaction()
          .execute(
              status -> {
                holdPool
                    .jdbc()
                    .sql(
                        """
                        SELECT set_config('lock_timeout', ?, true),
                               set_config('statement_timeout', ?, true)
                        """)
                    .param(String.valueOf(lockWait.toMillis()))
                    .param(String.valueOf(lockWait.plus(STATEMENT_SLACK).toMillis()))
                    .query()
                    .singleRow();
                return work.get();
              });
    } catch (DataAccessException e) {
      // 모든 문장이 기본 키로 한 행을 다루므로 락 말고는 오래 걸릴 일이 없다. 락을 이어서 여러 번 기다리면 lock_timeout 이 아니라
      // statement_timeout 이 먼저 닿는다. 어느 전략이든 같은 대기는 같은 코드로 답한다.
      if (SqlStates.has(e, SqlStates.LOCK_NOT_AVAILABLE)
          || SqlStates.has(e, SqlStates.QUERY_CANCELED)) {
        throw HoldRefusedException.lockTimeout();
      }
      throw e;
    }
  }
}
