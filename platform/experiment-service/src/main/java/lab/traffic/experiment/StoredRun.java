package lab.traffic.experiment;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.ScenarioDetail;

/** 실험 하나의 상세 · 1초 지표 · 실행 중 요청 신호. 상세는 이 객체를 잠그고 바꾼다(RunTracker). */
final class StoredRun {

  private final RunDetail detail;
  private final ScenarioDetail scenario;
  private final List<MetricSample> samples = new CopyOnWriteArrayList<>();
  private final AtomicBoolean cancelRequested = new AtomicBoolean();
  private final AtomicBoolean abortRequested = new AtomicBoolean();
  private final AtomicBoolean loadFinished = new AtomicBoolean();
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

  List<MetricSample> samples() {
    return samples;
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
    loadFinished.set(true);
  }

  boolean loadFinished() {
    return loadFinished.get();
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
