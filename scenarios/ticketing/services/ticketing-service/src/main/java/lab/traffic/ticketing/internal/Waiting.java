package lab.traffic.ticketing.internal;

import java.time.Duration;
import java.util.function.BooleanSupplier;

/** 조건이 맞을 때까지 짧게 쉬며 기다린다. 준비 · 검증 · 정리 작업에서만 쓴다. */
final class Waiting {

  private static final long STEP_MILLIS = 10;

  private Waiting() {}

  /** limit 안에 조건이 맞으면 true. */
  static boolean until(BooleanSupplier condition, Duration limit) {
    long deadline = System.nanoTime() + limit.toNanos();
    while (!condition.getAsBoolean()) {
      if (System.nanoTime() >= deadline) {
        return false;
      }
      try {
        Thread.sleep(STEP_MILLIS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException("기다리다 중단되었다", e);
      }
    }
    return true;
  }
}
