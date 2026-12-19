package lab.traffic.experiment;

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

/**
 * 실험 상태를 바꾸는 유일한 곳. 상태를 바꾸면 SSE 로 알린다. 종료 상태는 처음 정해진 것이 이긴다. 대기열 취소와 실행 스레드가 동시에 끝내려 해도 종료 상태 ·
 * {@code end} 이벤트는 한 번뿐이다.
 */
final class RunTracker {

  private static final Set<RunState> TERMINAL =
      Set.of(RunState.COMPLETED, RunState.CANCELLED, RunState.ABORTED, RunState.FAILED);

  private final Map<UUID, StoredRun> runs = new ConcurrentHashMap<>();
  private final RunSseHub sseHub;

  RunTracker(RunSseHub sseHub) {
    this.sseHub = sseHub;
  }

  static boolean isTerminal(RunState state) {
    return TERMINAL.contains(state);
  }

  void add(StoredRun run) {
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
  }

  /** 끝나지 않은 실험을 다음 상태로 옮긴다. 이미 끝났으면 false. */
  boolean advance(StoredRun run, RunState next) {
    synchronized (run) {
      RunDetail detail = run.detail();
      if (isTerminal(detail.getState())) {
        return false;
      }
      detail.setState(next);
      detail.setQueuePosition(null);
      sseHub.publishState(
          detail.getRunId(), new RunStateEvent(detail.getRunId(), next, OffsetDateTime.now()));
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
      sseHub.publishEnd(
          detail.getRunId(), new RunStateEvent(detail.getRunId(), terminal, now).endReason(reason));
      return true;
    }
  }
}
