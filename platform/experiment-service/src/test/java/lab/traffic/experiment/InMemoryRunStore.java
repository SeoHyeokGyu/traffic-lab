package lab.traffic.experiment;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import lab.traffic.contract.model.RunDetail;

/** 오케스트레이터 테스트용 RunStore. 저장된 값을 그대로 돌려준다. */
final class InMemoryRunStore implements RunStore {

  private final Map<UUID, RunDetail> runs = new ConcurrentHashMap<>();
  private final List<RunTransition> transitions = new CopyOnWriteArrayList<>();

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
