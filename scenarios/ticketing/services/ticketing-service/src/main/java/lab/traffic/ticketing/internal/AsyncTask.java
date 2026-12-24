package lab.traffic.ticketing.internal;

import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.TaskStatus;
import lombok.extern.slf4j.Slf4j;

/** 202 + 상태 조회로 진행하는 작업 하나(계약 문서 §2). 만들면 바로 가상 스레드에서 시작한다. */
@Slf4j
final class AsyncTask {

  private final UUID runId;
  private final OffsetDateTime startedAt = OffsetDateTime.now();
  private final CountDownLatch finished = new CountDownLatch(1);
  private volatile TaskStatus status;

  private AsyncTask(UUID runId) {
    this.runId = runId;
    this.status = new TaskStatus(runId, TaskState.RUNNING).startedAt(startedAt);
  }

  static AsyncTask start(String name, UUID runId, Runnable body) {
    AsyncTask task = new AsyncTask(runId);
    Thread.ofVirtual().name(name + "-" + runId).start(() -> task.run(name, body));
    return task;
  }

  private void run(String name, Runnable body) {
    TaskStatus result = new TaskStatus(runId, TaskState.FAILED).message(name + " 작업이 예기치 않게 중단되었다");
    try {
      body.run();
      result = new TaskStatus(runId, TaskState.SUCCEEDED).progress(1.0);
    } catch (RuntimeException e) {
      log.warn("run {}: {} failed", runId, name, e);
      result.message(e.getMessage());
    } finally {
      status = result.startedAt(startedAt).finishedAt(OffsetDateTime.now());
      finished.countDown();
    }
  }

  TaskStatus status() {
    return status;
  }

  boolean is(TaskState state) {
    return status.getState() == state;
  }

  /** 성공이든 실패든 끝날 때까지 기다린다. */
  void await() {
    try {
      finished.await();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("작업이 끝나기를 기다리다 중단되었다", e);
    }
  }
}
