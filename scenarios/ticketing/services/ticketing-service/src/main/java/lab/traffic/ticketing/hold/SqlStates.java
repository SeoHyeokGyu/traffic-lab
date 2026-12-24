package lab.traffic.ticketing.hold;

import java.sql.SQLException;

/** PostgreSQL 오류를 문구가 아니라 SQLSTATE 로 가른다. */
final class SqlStates {

  /** lock_timeout. */
  static final String LOCK_NOT_AVAILABLE = "55P03";

  /** statement_timeout. */
  static final String QUERY_CANCELED = "57014";

  private SqlStates() {}

  static boolean has(Throwable error, String state) {
    for (Throwable cause = error; cause != null; cause = cause.getCause()) {
      if (cause instanceof SQLException sql && state.equals(sql.getSQLState())) {
        return true;
      }
    }
    return false;
  }
}
