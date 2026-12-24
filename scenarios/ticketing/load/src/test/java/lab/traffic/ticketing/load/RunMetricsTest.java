package lab.traffic.ticketing.load;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class RunMetricsTest {

  private final AtomicLong clock = new AtomicLong();
  private final RunMetrics metrics = new RunMetrics(clock::get);
  private final FakeRun run = new FakeRun();

  @Test
  void lastValueIsTheRatioOfTheWholeSecondNotOfTheLastRequest() {
    for (int i = 0; i < 100; i++) {
      at(i * 5, () -> metrics.holdAnswered(run, false));
    }
    for (int i = 0; i < 25; i++) {
      at(500 + i, () -> metrics.holdAnswered(run, true));
    }

    assertThat(run.lastMetric("holdSuccessRate")).isEqualTo(0.2);
  }

  @Test
  void answersOlderThanASecondNoLongerCount() {
    at(0, () -> metrics.holdAnswered(run, true));
    at(600, () -> metrics.holdAnswered(run, false));
    assertThat(run.lastMetric("holdSuccessRate")).isEqualTo(0.5);

    at(1000, () -> metrics.holdAnswered(run, false));

    assertThat(run.lastMetric("holdSuccessRate")).isZero();
  }

  @Test
  void paymentP99IsAPercentileOfTheLastSecond() {
    at(0, () -> metrics.paymentSucceeded(run, 9_999));
    for (int i = 1; i <= 200; i++) {
      double latency = i;
      at(1000 + i, () -> metrics.paymentSucceeded(run, latency));
    }

    assertThat(run.lastMetric("paymentP99")).isEqualTo(198);
  }

  private void at(long millis, Runnable action) {
    clock.set(millis * 1_000_000);
    action.run();
  }
}
