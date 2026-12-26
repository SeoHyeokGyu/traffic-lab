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

  /** 주 요청의 응답 분류 건수와 성공 요청 지연 시간(ms)을 기록한다. */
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

  /** 시나리오 고유 지표의 현재 초 마지막 값을 기록한다. */
  void recordScenarioMetric(String metricId, double value) {
    scenarioMetrics.put(metricId, value);
  }

  /** 현재 활성 가상 사용자(또는 목표 RPS) 수를 갱신한다. */
  void setActiveUsers(int count) {
    activeUsers.set(Math.max(0, count));
  }

  /** 현재 초의 카운터·지연 분포·시나리오 지표를 스냅샷으로 꺼내고 버킷을 초기화한다. */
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

  /** 오름차순 정렬된 지연 목록에서 nearest-rank 방식으로 백분위(소수 둘째 자리 반올림)를 계산한다. */
  private static double percentile(List<Double> sorted, double q) {
    if (sorted.isEmpty()) {
      return 0.0;
    }
    int index = (int) Math.ceil(q * sorted.size()) - 1;
    return Math.round(sorted.get(Math.clamp(index, 0, sorted.size() - 1)) * 100.0) / 100.0;
  }

  /** 1초 구간 지표 스냅샷 레코드. */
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
