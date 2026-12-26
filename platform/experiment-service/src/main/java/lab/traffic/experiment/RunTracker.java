package lab.traffic.experiment;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import lab.traffic.contract.model.EndReason;
import lab.traffic.contract.model.RunDetail;
import lab.traffic.contract.model.RunState;
import lab.traffic.contract.model.RunStateEvent;
import lab.traffic.experiment.RunStore.RunTransition;
import lombok.extern.slf4j.Slf4j;

/**
 * 실험 상태를 바꾸는 유일한 곳. 상태를 바꾸면 SSE 로 알리고 상세와 전이 기록을 RunStore 에 남긴다. 읽기는 메모리에서 한다. 저장에 실패해도 실험은 계속하고
 * 오류를 남긴다(측정 중인 실험을 DB 때문에 멈추지 않는다). 종료 상태는 처음 정해진 것이 이긴다. 대기열 취소와 실행 스레드가 동시에 끝내려 해도 종료 상태 ·
 * {@code end} 이벤트는 한 번뿐이다.
 */
@Slf4j
final class RunTracker {

  private static final Set<RunState> TERMINAL =
      Set.of(RunState.COMPLETED, RunState.CANCELLED, RunState.ABORTED, RunState.FAILED);

  private static final int TERMINAL_SAVE_ATTEMPTS = 3;
  private static final Duration TERMINAL_SAVE_BACKOFF = Duration.ofMillis(100);

  private final Map<UUID, StoredRun> runs = new ConcurrentHashMap<>();
  private final RunSseHub sseHub;
  private final RunStore store;

  RunTracker(RunSseHub sseHub, RunStore store) {
    this.sseHub = sseHub;
    this.store = store;
  }

  static boolean isTerminal(RunState state) {
    return TERMINAL.contains(state);
  }

  /** 새 실험을 등록하고 QUEUED 전이를 남긴다. */
  void add(StoredRun run) {
    RunDetail detail = run.detail();
    runs.put(detail.getRunId(), run);
    persist(
        detail,
        new RunTransition(detail.getRunId(), null, detail.getState(), detail.getCreatedAt(), null));
  }

  /** DB 에서 다시 읽은 실험을 올린다. 전이를 남기지 않는다. */
  void restore(StoredRun run) {
    runs.put(run.detail().getRunId(), run);
  }

  Optional<StoredRun> find(UUID runId) {
    return Optional.ofNullable(runs.get(runId));
  }

  Collection<StoredRun> all() {
    return runs.values();
  }

  void remove(UUID runId) {
    runs.remove(runId);
    try {
      store.delete(runId);
    } catch (RuntimeException e) {
      log.error("run {}: delete from platform-db failed", runId, e);
    }
  }

  /** 끝나지 않은 실험을 다음 상태로 옮긴다. 이미 끝났으면 false. */
  boolean advance(StoredRun run, RunState next) {
    synchronized (run) {
      RunDetail detail = run.detail();
      RunState current = detail.getState();
      if (isTerminal(current)) {
        return false;
      }
      OffsetDateTime now = OffsetDateTime.now();
      detail.setState(next);
      detail.setQueuePosition(null);
      persist(detail, new RunTransition(detail.getRunId(), current, next, now, null));
      sseHub.publishState(detail.getRunId(), new RunStateEvent(detail.getRunId(), next, now));
      return true;
    }
  }

  /** 종료 상태로 옮긴다. 이미 끝났으면 아무것도 하지 않고 false. */
  boolean finish(StoredRun run, RunState terminal, EndReason reason) {
    return finishIf(run, null, terminal, reason);
  }

  /** 지금 상태가 expected 일 때만(null 이면 끝나지 않았으면) 종료 상태로 옮긴다. */
  boolean finishIf(StoredRun run, RunState expected, RunState terminal, EndReason reason) {
    synchronized (run) {
      RunDetail detail = run.detail();
      RunState current = detail.getState();
      if (isTerminal(current) || (expected != null && current != expected)) {
        return false;
      }
      OffsetDateTime now = OffsetDateTime.now();
      detail.setState(terminal);
      detail.setQueuePosition(null);
      detail.setEndReason(reason);
      detail.setFinishedAt(now);
      persist(detail, new RunTransition(detail.getRunId(), current, terminal, now, reason));
      sseHub.publishEnd(
          detail.getRunId(), new RunStateEvent(detail.getRunId(), terminal, now).endReason(reason));
      return true;
    }
  }

  /**
   * 종료 상태는 몇 번 더 저장해 본다. 남지 않으면 다시 뜰 때 진행 중으로 읽혀 FAILED 로 덮인다. 실험 잠금 안에서 부르므로 기다림은 짧게 둔다(취소 · 킬
   * 스위치가 같은 잠금을 쓴다).
   */
  private void persist(RunDetail detail, RunTransition transition) {
    int attempts = isTerminal(transition.to()) ? TERMINAL_SAVE_ATTEMPTS : 1;
    boolean interrupted = false;
    try {
      for (int attempt = 1; ; attempt++) {
        try {
          store.saveWithTransition(detail, transition);
          return;
        } catch (RuntimeException e) {
          if (attempt >= attempts) {
            log.error(
                "run {}: saving {} -> {} to platform-db failed",
                detail.getRunId(),
                transition.from(),
                transition.to(),
                e);
            return;
          }
          log.warn(
              "run {}: saving {} -> {} failed, retrying: {}",
              detail.getRunId(),
              transition.from(),
              transition.to(),
              e.getMessage());
          interrupted |= sleepBeforeRetry(attempt);
        }
      }
    } finally {
      if (interrupted) {
        Thread.currentThread().interrupt();
      }
    }
  }

  /**
   * 서비스 종료 인터럽트가 저장 중에 닿으면 저장이 실패하고 표시가 남는다. 표시를 지워야 다시 저장할 수 있다.
   *
   * @return 인터럽트됐으면 true. 부른 쪽이 표시를 되살린다.
   */
  private static boolean sleepBeforeRetry(int attempt) {
    if (Thread.interrupted()) {
      return true;
    }
    try {
      Thread.sleep(TERMINAL_SAVE_BACKOFF.multipliedBy(attempt));
      return false;
    } catch (InterruptedException e) {
      return true;
    }
  }
}
