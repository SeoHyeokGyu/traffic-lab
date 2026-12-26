package lab.traffic.loadrunner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import lab.traffic.loadrunner.api.Outcome;

/** 1초 단위로 주 요청의 결과 분류·지연 분포·시나리오 지표를 수집하는 스레드 안전 버킷. */
final class SecondBucket {

  private final LongAdder success = new LongAdder();
  private final LongAdder rejected = new LongAdder();
  private final LongAdder contention = new LongAdder();
  private final LongAdder failure = new LongAdder();
  private final List<Double> latenciesMillis = Collections.synchronizedList(new ArrayList<>());
  private final Map<String, Double> scenarioMetrics = new ConcurrentHashMap<>();
  private final AtomicInteger activeUsers = new AtomicInteger();

  void recordPrimary(Outcome outcome, double latencyMillis) {
    switch (outcome) {
      case SUCCESS -> {
        success.increment();
        // 지연 백분위는 성공한 요청만으로 계산한다(기능 명세 §4.3).
        latenciesMillis.add(latencyMillis);
      }
      case REJECTED -> rejected.increment();
      case CONTENTION -> contention.increment();
      case FAILURE -> failure.increment();
    }
  }

  void recordScenarioMetric(String metricId, double value) {
    scenarioMetrics.put(metricId, value);
  }

  void setActiveUsers(int count) {
    activeUsers.set(Math.max(0, count));
  }

  BucketSnapshot snapshotAndReset() {
    long s = success.sumThenReset();
    long r = rejected.sumThenReset();
    long c = contention.sumThenReset();
    long f = failure.sumThenReset();

    List<Double> copy;
    synchronized (latenciesMillis) {
      copy = new ArrayList<>(latenciesMillis);
      latenciesMillis.clear();
    }
    Collections.sort(copy);

    Map<String, Double> metricsCopy = Map.copyOf(scenarioMetrics);
    scenarioMetrics.clear();

    double p50 = percentile(copy, 0.50);
    double p95 = percentile(copy, 0.95);
    double p99 = percentile(copy, 0.99);
    return new BucketSnapshot(s, r, c, f, p50, p95, p99, activeUsers.get(), metricsCopy);
  }

  private static double percentile(List<Double> sorted, double q) {
    if (sorted.isEmpty()) {
      return 0.0;
    }
    int index = (int) Math.ceil(q * sorted.size()) - 1;
    return Math.round(sorted.get(Math.clamp(index, 0, sorted.size() - 1)) * 100.0) / 100.0;
  }

  record BucketSnapshot(
      long success,
      long rejected,
      long contention,
      long failure,
      double p50,
      double p95,
      double p99,
      int activeVirtualUsers,
      Map<String, Double> scenarioMetrics) {}
}
