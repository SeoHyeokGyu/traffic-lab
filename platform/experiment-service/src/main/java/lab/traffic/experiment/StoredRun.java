package lab.traffic.experiment;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.ScenarioDetail;

/** 실험 하나의 상세 · 1초 지표 · 실행 중 요청 신호. 상세는 이 객체를 잠그고 바꾼다(RunTracker). */
final class StoredRun {

  private final RunDetail detail;
  private final ScenarioDetail scenario;
  // 1초마다 하나씩 쌓이고 읽기는 드물어 쓰기마다 복사하지 않는다. 읽을 때 복사한다.
  private final List<MetricSample> samples = new ArrayList<>();
  private final AtomicBoolean cancelRequested = new AtomicBoolean();
  private final AtomicBoolean abortRequested = new AtomicBoolean();
  private final AtomicReference<Long> loadFinishedNanos = new AtomicReference<>();
  private volatile ServerMetrics serverMetrics;
  private volatile Integer faultAppliedAtSecond;
  private volatile Integer faultClearedAtSecond;

  /**
   * @param scenario 실행할 때 쓰는 manifest. DB 에서 다시 읽은 실험은 실행하지 않으므로 null 이다.
   */
  StoredRun(RunDetail detail, ScenarioDetail scenario) {
    this.detail = detail;
    this.scenario = scenario;
  }

  RunDetail detail() {
    return detail;
  }

  ScenarioDetail scenario() {
    return scenario;
  }

  void addSample(MetricSample sample) {
    synchronized (samples) {
      samples.add(sample);
    }
  }

  List<MetricSample> samples() {
    synchronized (samples) {
      return List.copyOf(samples);
    }
  }

  boolean isTerminal() {
    return RunTracker.isTerminal(detail.getState());
  }

  void requestCancel() {
    cancelRequested.set(true);
  }

  boolean cancelRequested() {
    return cancelRequested.get();
  }

  void requestAbort() {
    abortRequested.set(true);
  }

  boolean abortRequested() {
    return abortRequested.get();
  }

  void markLoadFinished() {
    loadFinishedNanos.compareAndSet(null, System.nanoTime());
  }

  boolean loadFinished() {
    return loadFinishedNanos.get() != null;
  }

  /** load-runner 가 부하를 끝냈다고 알린 {@link System#nanoTime()}. 알리지 않았으면 null. */
  Long loadFinishedNanos() {
    return loadFinishedNanos.get();
  }

  void serverMetrics(ServerMetrics metrics) {
    serverMetrics = metrics;
  }

  /** 부하를 시작하기 전이거나 준비에 실패했으면 null. */
  ServerMetrics serverMetrics() {
    return serverMetrics;
  }

  void faultApplied(int second) {
    faultAppliedAtSecond = second;
  }

  void faultCleared(int second) {
    faultClearedAtSecond = second;
  }

  /**
   * load-runner 의 {@code second = s} 지표는 부하 시작 뒤 (s-1, s] 초 구간이다. 장애를 e초에 적용했으면 s > e 인 구간부터 걸려 있다.
   */
  boolean faultActiveAt(int second) {
    Integer applied = faultAppliedAtSecond;
    Integer cleared = faultClearedAtSecond;
    return applied != null && second > applied && (cleared == null || second <= cleared);
  }
}
