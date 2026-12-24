package lab.traffic.ticketing.internal;

import java.util.UUID;
import lab.traffic.contract.model.TaskState;

/** 실험 하나의 상태. prepare 를 받아들일 때 만들고 reset 이 끝나면 버린다. */
final class Run {

  private final UUID id;
  private final RunPlan plan;
  private volatile AsyncTask prepare;
  private volatile boolean cancelled;

  Run(UUID id, RunPlan plan) {
    this.id = id;
    this.plan = plan;
  }

  UUID id() {
    return id;
  }

  RunPlan plan() {
    return plan;
  }

  AsyncTask prepare() {
    return prepare;
  }

  void startPrepare(Runnable body) {
    prepare = AsyncTask.start("prepare", id, body);
  }

  /** 준비를 그만두게 한다. JDBC 호출 중인 스레드를 끊지 않고, 준비 작업이 다음 확인 지점에서 스스로 멈춘다. */
  void cancel() {
    cancelled = true;
  }

  boolean isCancelled() {
    return cancelled;
  }

  boolean isPrepared() {
    return prepare.is(TaskState.SUCCEEDED) && !cancelled;
  }
}
