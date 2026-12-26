package lab.traffic.experiment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import lab.traffic.contract.model.RunDetail;

/** 오케스트레이터 테스트용 RunStore. 저장된 값을 그대로 돌려준다. */
final class InMemoryRunStore implements RunStore {

  private final Map<UUID, RunDetail> runs = new ConcurrentHashMap<>();
  private final List<RunTransition> transitions = new CopyOnWriteArrayList<>();
  private final AtomicInteger failingTerminalSaves = new AtomicInteger();
  private final AtomicBoolean interruptTerminalSave = new AtomicBoolean();

  /** 다음 n 번의 종료 상태 저장을 실패시킨다(platform-db 일시 장애). */
  void failTerminalSaves(int n) {
    failingTerminalSaves.set(n);
  }

  /** 다음 종료 상태 저장 중에 인터럽트가 닿은 것처럼 한다. 가상 스레드에서는 DB 소켓이 닫혀 저장이 실패하고 표시가 남는다. */
  void interruptNextTerminalSave() {
    interruptTerminalSave.set(true);
  }

  @Override
  public void saveWithTransition(RunDetail detail, RunTransition transition) {
    if (RunTracker.isTerminal(transition.to()) && interruptTerminalSave.getAndSet(false)) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("socket closed by interrupt");
    }
    if (RunTracker.isTerminal(transition.to()) && failingTerminalSaves.getAndDecrement() > 0) {
      throw new IllegalStateException("platform-db unavailable");
    }
    save(detail);
    recordTransition(transition);
  }

  @Override
  public void save(RunDetail detail) {
    runs.put(detail.getRunId(), detail);
  }

  @Override
  public void recordTransition(RunTransition transition) {
    transitions.add(transition);
  }

  @Override
  public List<RunDetail> findAll() {
    List<RunDetail> all = new ArrayList<>(runs.values());
    all.sort(Comparator.comparing(RunDetail::getCreatedAt));
    return all;
  }

  @Override
  public List<RunTransition> findTransitions(UUID runId) {
    return transitions.stream().filter(t -> t.runId().equals(runId)).toList();
  }

  @Override
  public void delete(UUID runId) {
    runs.remove(runId);
    transitions.removeIf(t -> t.runId().equals(runId));
  }
}
