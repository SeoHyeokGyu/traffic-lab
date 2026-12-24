package lab.traffic.ticketing.internal;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 실험 하나의 SERVER 지표(manifest 의 prometheusName). 실험이 끝나면 {@link #remove()} 로 지워 끝난 실험의 시계열이 쌓이지 않게
 * 한다.
 */
public final class RunMetrics {

  private final MeterRegistry registry;
  private final Counter expired;
  private final AtomicLong doubleSold = new AtomicLong();
  private final Timer lockWait;
  private final List<Meter> meters;

  RunMetrics(MeterRegistry registry, Run run) {
    this.registry = registry;
    Tags runId = Tags.of("run_id", run.id().toString());
    // Prometheus 이름은 뒤에 _total, _seconds 가 붙는다.
    expired =
        Counter.builder("ticketing.hold.expired")
            .description("Seats released because the hold expired unpaid")
            .tags(runId)
            .register(registry);
    Gauge doubleSoldGauge =
        Gauge.builder("ticketing.double.sold", doubleSold, AtomicLong::get)
            .description("Seats confirmed to two or more people")
            .tags(runId)
            .register(registry);
    lockWait =
        Timer.builder("ticketing.lock.wait")
            .description("Time to acquire the seat row lock")
            .tags(runId)
            .publishPercentileHistogram()
            .minimumExpectedValue(Duration.ofMillis(1))
            .maximumExpectedValue(Duration.ofSeconds(10))
            .register(registry);
    meters = List.of(expired, doubleSoldGauge, lockWait);
  }

  /** 락을 얻지 못하고 시간을 넘긴 요청은 넣지 않는다. 그쪽은 경합 실패로 센다. */
  public void lockAcquired(Duration waited) {
    lockWait.record(waited);
  }

  void seatsReleased(int count) {
    expired.increment(count);
  }

  void doubleSold(long seats) {
    doubleSold.set(seats);
  }

  void remove() {
    meters.forEach(registry::remove);
  }
}
