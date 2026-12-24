package lab.traffic.ticketing.internal;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lab.traffic.contract.model.FieldError;
import lab.traffic.contract.model.RunSettings;
import lab.traffic.contract.model.TaskState;
import lab.traffic.contract.model.TaskStatus;
import lab.traffic.ticketing.db.HoldPool;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 실험 하나의 준비와 정리(계약 문서 §2). 한 번에 실험 하나만 받는다.
 *
 * <p>상태를 메모리에 두므로 서비스 인스턴스가 하나라고 전제한다. 다시 뜨면 상태를 잃지만 다음 prepare 가 남은 데이터를 모두 지운다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
class RunLifecycle {

  private static final int REMEMBERED_RESETS = 16;

  private final RunPlanner planner;
  private final SeatStore seatStore;
  private final HoldPool holdPool;

  private Run current;

  /** 최근에 정리한 실험. 늦게 도착한 prepare 가 끝난 실험을 되살려 자리를 계속 차지하는 것도 이것으로 막는다. */
  private final Map<UUID, AsyncTask> resets =
      new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, AsyncTask> eldest) {
          return size() > REMEMBERED_RESETS;
        }
      };

  List<FieldError> validate(RunSettings settings) {
    return planner.validate(settings);
  }

  synchronized TaskStatus startPrepare(UUID runId, RunSettings settings) {
    if (resets.containsKey(runId)) {
      throw Problems.conflict("이미 정리한 실험이다: " + runId);
    }
    if (current != null && current.id().equals(runId)) {
      return current.prepare().status();
    }
    RunPlan plan = planner.plan(settings);
    if (current != null && !isAbandoned(current)) {
      throw Problems.conflict("다른 실험이 준비 중이거나 실행 중이다. 요청한 runId: " + runId);
    }
    Run run = new Run(runId, plan);
    run.startPrepare(() -> prepare(run));
    current = run;
    return run.prepare().status();
  }

  /** 준비나 정리에 실패한 실험은 자리를 내준다. 남은 데이터는 다음 prepare 가 지운다(계약 문서 §2). */
  private boolean isAbandoned(Run run) {
    AsyncTask reset = resets.get(run.id());
    return reset == null ? run.prepare().is(TaskState.FAILED) : reset.is(TaskState.FAILED);
  }

  private void prepare(Run run) {
    holdPool.resize(run.plan().dbPoolSize());
    seatStore.recreate(run.id(), new SeatLayout(run.plan().seatCount()), run::isCancelled);
  }

  synchronized TaskStatus prepareStatus(UUID runId) {
    return requireCurrent(runId).prepare().status();
  }

  /** 준비가 끝나 부하를 받을 수 있는 실험. */
  synchronized Run requirePrepared(UUID runId) {
    Run run = requireCurrent(runId);
    if (!run.isPrepared()) {
      throw Problems.notFound("준비가 끝나지 않은 실험이다: " + runId);
    }
    return run;
  }

  synchronized Run requireCurrent(UUID runId) {
    if (current == null || !current.id().equals(runId)) {
      throw Problems.notFound("준비된 실험이 아니다: " + runId);
    }
    return current;
  }

  /** 준비한 적이 없거나(prepare 가 거절됨) 서비스가 다시 떠서 모르는 실험이어도 남은 행을 지운다. */
  synchronized TaskStatus startReset(UUID runId) {
    AsyncTask existing = resets.get(runId);
    if (existing != null) {
      return existing.status();
    }
    Run run = current != null && current.id().equals(runId) ? current : null;
    if (run != null) {
      // 202 로 답한 순간부터 이 실험은 요청도 검증도 받지 않는다.
      run.cancel();
    }
    AsyncTask reset =
        AsyncTask.start(
            "reset",
            runId,
            () -> {
              if (run == null) {
                seatStore.delete(runId);
              } else {
                reset(run);
              }
            });
    resets.put(runId, reset);
    return reset.status();
  }

  private void reset(Run run) {
    run.prepare().await();
    try {
      seatStore.delete(run.id());
    } finally {
      restoreDefaultPool(run);
    }
    synchronized (this) {
      if (current == run) {
        current = null;
      }
    }
  }

  /**
   * 큰 풀을 그대로 두면 다음 실험까지 대상 DB 의 연결 상한을 다른 시나리오와 나눠 쓰지 못한다. 정리의 성패는 데이터를 지웠는지로 정하므로 여기서 실패하면 기록만 한다.
   */
  private void restoreDefaultPool(Run run) {
    try {
      holdPool.resize(null);
    } catch (IllegalStateException e) {
      log.warn("run {}: restoring the default hold pool size failed", run.id(), e);
    }
  }

  synchronized TaskStatus resetStatus(UUID runId) {
    AsyncTask reset = resets.get(runId);
    // 모르는 실험은 지울 것이 없다고 본다. experiment-service 는 404 를 일시 오류로 보고 제한 시간까지 다시 묻는다.
    return reset == null
        ? new TaskStatus(runId, TaskState.SUCCEEDED).progress(1.0)
        : reset.status();
  }
}
