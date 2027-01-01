package lab.traffic.experiment;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.ScenarioDetail;
import lombok.extern.slf4j.Slf4j;

/**
 * 실험 하나의 서버 지표(대상 서비스 CPU · DB 커넥션 · 시나리오 지표). 부하 중에는 따로 도는 스레드가 읽어 두고, 1초 지표를 받는 쪽은 붙이기만 한다.
 *
 * <p>load-runner 는 1초 지표의 응답을 받은 뒤 다음 1초를 센다. 받는 쪽에서 조회하면 Prometheus 가 느린 만큼 "1초"가 길어져 TPS 가 부풀고
 * 표본이 준다.
 *
 * <p>Prometheus 가 없거나 느려도 실험은 그대로 끝난다. 값이 없으면 0 으로 채우지 않고 비운다.
 */
@Slf4j
final class ServerMetrics {

  /** 조회가 실패해도 마지막으로 읽은 값을 이때까지는 쓴다. */
  private static final Duration STALE_AFTER = Duration.ofSeconds(30);

  private final PrometheusMetricsClient prometheus;
  private final String runId;
  private final List<ServerMetricQuery> queries;
  private final String cpuQuery;
  private final String connectionsQuery;
  private final Duration interval;
  private final Duration settledTimeout;
  private final LongSupplier nanoTime;

  private final Map<String, Reading> readings = new ConcurrentHashMap<>();
  private final Set<String> seenDuringLoad = ConcurrentHashMap.newKeySet();
  private volatile boolean stopped;
  private Thread reader;

  ServerMetrics(
      PrometheusMetricsClient prometheus,
      RunDetail detail,
      ScenarioDetail scenario,
      ExperimentProperties properties,
      LongSupplier nanoTime) {
    this.prometheus = prometheus;
    this.runId = detail.getRunId().toString();
    this.queries =
        ServerMetricQuery.of(scenario.getManifest(), detail.getStrategy(), detail.getRunId());
    String app = detail.getScenarioId().toUpperCase(Locale.ROOT) + "-SERVICE";
    this.cpuQuery = "process_cpu_usage{eureka_app=\"" + app + "\"}";
    // 5.1 은 시험 대상 풀(hold)과 내부 API 용 풀(control)을 나눠 쓴다. 보려는 것은 시험 대상 풀이다.
    this.connectionsQuery =
        "hikaricp_connections_active{eureka_app=\"" + app + "\",pool!=\"control\"}";
    this.interval = properties.serverMetricsInterval();
    this.settledTimeout = properties.settledMetricsTimeout();
    this.nanoTime = nanoTime;
  }

  synchronized void start() {
    if (prometheus.enabled() && !stopped && reader == null) {
      reader = Thread.ofVirtual().name("server-metrics-" + runId).start(this::readUntilStopped);
    }
  }

  /** 읽기를 멈춘다. 이미 보낸 조회의 결과는 늦게 와도 버린다. 읽어 둔 값은 남아 마지막 1초 지표에도 붙는다. */
  synchronized void stop() {
    stopped = true;
    if (reader != null) {
      reader.interrupt();
    }
  }

  /** 읽어 둔 값을 1초 지표에 붙인다. 조회하지 않으므로 기다리지 않는다. load-runner 가 보낸 값은 덮지 않는다. */
  void attachTo(MetricSample sample) {
    if (!prometheus.enabled()) {
      return;
    }
    if (sample.getTargetCpu() == null) {
      sample.setTargetCpu(latest(cpuQuery));
    }
    Double connections = latest(connectionsQuery);
    if (sample.getDbActiveConnections() == null && connections != null) {
      sample.setDbActiveConnections(connections.intValue());
    }
    Map<String, Double> scenario =
        sample.getScenario() == null ? new HashMap<>() : new HashMap<>(sample.getScenario());
    for (ServerMetricQuery query : queries) {
      Double value = latest(query.live());
      if (value != null && scenario.get(query.id()) == null) {
        scenario.put(query.id(), value);
      }
    }
    sample.setScenario(scenario);
  }

  /**
   * 요약에 쓸 실험 전체의 값을 읽는다. 전체 제한 시간이 지나면 그때까지 읽은 것만 쓴다. 기다리는 중에 인터럽트되면 표시를 남기고 바로 돌아온다.
   *
   * @param loadSeconds 실제로 부하를 준 시간. 매진 · 취소로 설정보다 일찍 끝날 수 있다
   */
  SettledMetrics settle(double loadSeconds) {
    Map<String, Double> values = new ConcurrentHashMap<>();
    if (prometheus.enabled() && !queries.isEmpty()) {
      Thread settling =
          Thread.ofVirtual()
              .name("settled-metrics-" + runId)
              .start(() -> readSettled(loadSeconds, values));
      try {
        if (!settling.join(settledTimeout)) {
          log.warn("run {}: settled server metrics not read within {}", runId, settledTimeout);
        }
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      } finally {
        settling.interrupt();
      }
    }
    return new SettledMetrics(Map.copyOf(values), peakIds());
  }

  /** 마지막 조회를 하지 않을 때(서비스 종료)의 요약 기준. */
  SettledMetrics unsettled() {
    return new SettledMetrics(Map.of(), peakIds());
  }

  private Set<String> peakIds() {
    return queries.stream()
        .filter(query -> query.kind() == ServerMetricQuery.Kind.GAUGE)
        .map(ServerMetricQuery::id)
        .collect(Collectors.toUnmodifiableSet());
  }

  private void readSettled(double loadSeconds, Map<String, Double> values) {
    for (ServerMetricQuery query : queries) {
      boolean rate = query.kind() == ServerMetricQuery.Kind.RATE;
      // 부하 중에 없던 카운터는 후처리에서만 늘어난 것이라 부하 시간으로 나누면 틀린다.
      if (rate && (loadSeconds <= 0 || !seenDuringLoad.contains(query.id()))) {
        continue;
      }
      try {
        Double value = prometheus.query(query.settled());
        if (value != null) {
          values.put(query.id(), rate ? value / loadSeconds : value);
        }
      } catch (RuntimeException e) {
        if (Thread.currentThread().isInterrupted()) {
          return;
        }
        log.warn("run {}: reading settled {} failed: {}", runId, query.id(), e.getMessage());
      }
    }
  }

  private void readUntilStopped() {
    List<String> live =
        Stream.concat(
                Stream.of(cpuQuery, connectionsQuery),
                queries.stream().map(ServerMetricQuery::live))
            .toList();
    while (!stopped) {
      for (String promql : live) {
        read(promql, value -> keep(promql, value));
      }
      // rate 는 표본이 둘 있어야 나와 짧은 실험에서는 끝까지 비어 있을 수 있다. 카운터가 있었는지는 누적값으로 본다.
      for (ServerMetricQuery query : queries) {
        if (query.kind() == ServerMetricQuery.Kind.RATE && !seenDuringLoad.contains(query.id())) {
          read(query.settled(), value -> markSeen(query.id(), value));
        }
      }
      try {
        Thread.sleep(interval);
      } catch (InterruptedException e) {
        return;
      }
    }
  }

  /** 멈췄으면 조회하지 않는다. 실패하면 읽어 둔 값을 그대로 둔다. */
  private void read(String promql, Consumer<Double> use) {
    if (stopped) {
      return;
    }
    try {
      use.accept(prometheus.query(promql));
    } catch (RuntimeException e) {
      log.debug("run {}: prometheus query failed for {}: {}", runId, promql, e.getMessage());
    }
  }

  private synchronized void keep(String promql, Double value) {
    if (stopped) {
      return;
    }
    if (value == null) {
      readings.remove(promql);
    } else {
      readings.put(promql, new Reading(value, nanoTime.getAsLong()));
    }
  }

  private synchronized void markSeen(String id, Double value) {
    if (!stopped && value != null) {
      seenDuringLoad.add(id);
    }
  }

  private Double latest(String promql) {
    Reading reading = readings.get(promql);
    return reading == null || nanoTime.getAsLong() - reading.readAt() > STALE_AFTER.toNanos()
        ? null
        : reading.value();
  }

  private record Reading(double value, long readAt) {}

  /**
   * 요약에 쓰는 서버 지표.
   *
   * @param values 끝난 뒤에 읽은 값. 못 읽은 지표는 없고, 그때는 마지막 1초 지표의 값을 쓴다
   * @param peakIds 마지막 값이 아니라 실험 중의 최댓값으로 요약하는 지표
   */
  record SettledMetrics(Map<String, Double> values, Set<String> peakIds) {

    static final SettledMetrics NONE = new SettledMetrics(Map.of(), Set.of());
  }
}
