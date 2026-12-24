package lab.traffic.ticketing.load;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.LongSupplier;
import lab.traffic.loadrunner.api.ScenarioRunContext;

/**
 * 실험 하나의 LOAD 지표.
 *
 * <p>load-runner 는 지표마다 1초 동안 마지막에 받은 값만 남긴다. 요청마다 0 이나 1 을 보내면 그 초의 마지막 요청 하나의 결과가 될 뿐이다. 그래서 응답을
 * 받을 때마다 직전 1초를 모아 계산한 값을 보낸다. 집계가 끊기는 시각을 알 필요가 없고, 어느 값이 마지막으로 남아도 1초치 비율이다.
 */
final class RunMetrics {

  private static final long WINDOW_NANOS = 1_000_000_000L;

  private record Sample(long atNanos, double value) {}

  private final LongSupplier nanoTime;
  private final Deque<Sample> holds = new ArrayDeque<>();
  private final Deque<Sample> payments = new ArrayDeque<>();
  private int holdSuccesses;

  RunMetrics(LongSupplier nanoTime) {
    this.nanoTime = nanoTime;
  }

  // 계산한 순서대로 기록해야 늦은 값이 새 값을 덮지 않는다. 그래서 recordMetric 까지 같은 락 안에서 부른다.

  synchronized void holdAnswered(ScenarioRunContext context, boolean success) {
    long now = nanoTime.getAsLong();
    holds.addLast(new Sample(now, success ? 1 : 0));
    holdSuccesses += success ? 1 : 0;
    while (now - holds.getFirst().atNanos() >= WINDOW_NANOS) {
      holdSuccesses -= (int) holds.removeFirst().value();
    }
    context.recordMetric("holdSuccessRate", (double) holdSuccesses / holds.size());
  }

  /** 지연 백분위는 성공한 요청만으로 계산한다(기능 명세 §4.3). */
  synchronized void paymentSucceeded(ScenarioRunContext context, double latencyMillis) {
    long now = nanoTime.getAsLong();
    payments.addLast(new Sample(now, latencyMillis));
    while (now - payments.getFirst().atNanos() >= WINDOW_NANOS) {
      payments.removeFirst();
    }
    double[] sorted = payments.stream().mapToDouble(Sample::value).sorted().toArray();
    context.recordMetric("paymentP99", sorted[(int) Math.ceil(0.99 * sorted.length) - 1]);
  }
}
