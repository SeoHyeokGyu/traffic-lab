package lab.traffic.delivery.internal;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;

/**
 * 지금 준비 · 실행 중인 실험 하나(계약 문서 §2 "한 번에 실험 하나"). 비즈니스 API({@code OrderController} 등)는 요청에 {@code
 * runId}를 받지 않고 이 상태를 본다 — 플랫폼 전체가 실험을 한 번에 하나만 돌리기 때문이다(§4.2).
 */
@Component
public class RunState {

  public record Settings(int storeCount, int orderAmountMinWon, int orderAmountMaxWon) {

    public static Settings fromRunSettings(Map<String, Object> settings) {
      return new Settings(
          intSetting(settings, "storeCount", 100),
          intSetting(settings, "orderAmountMinWon", 10_000),
          intSetting(settings, "orderAmountMaxWon", 30_000));
    }

    private static int intSetting(Map<String, Object> settings, String key, int fallback) {
      return settings.get(key) instanceof Number n ? n.intValue() : fallback;
    }
  }

  public record CurrentRun(UUID runId, Settings settings) {}

  /** 같은 runId로 다시 보낸 것(재전송)과 새로 시작하는 것을 호출자가 가를 수 있어야 한다 — 재전송은 데이터를 건드리면 안 된다. */
  public enum StartOutcome {
    FRESH_START,
    SAME_RUN_RETRY,
    OTHER_RUN_CONFLICT
  }

  private final AtomicReference<CurrentRun> ref = new AtomicReference<>();

  /**
   * 같은 runId로 다시 부르면(다시 보내기) {@code SAME_RUN_RETRY}. 다른 runId가 이미 준비 중이면 {@code
   * OTHER_RUN_CONFLICT}.
   */
  public StartOutcome start(UUID runId, Settings settings) {
    if (ref.compareAndSet(null, new CurrentRun(runId, settings))) {
      return StartOutcome.FRESH_START;
    }
    return isCurrent(runId) ? StartOutcome.SAME_RUN_RETRY : StartOutcome.OTHER_RUN_CONFLICT;
  }

  public boolean isCurrent(UUID runId) {
    var current = ref.get();
    return current != null && current.runId().equals(runId);
  }

  public Optional<CurrentRun> current() {
    return Optional.ofNullable(ref.get());
  }

  public CurrentRun require(UUID runId) {
    var current = ref.get();
    if (current == null || !current.runId().equals(runId)) {
      throw new IllegalStateException("준비된 실험이 아니다: " + runId);
    }
    return current;
  }

  public void clear(UUID runId) {
    ref.updateAndGet(
        current -> (current != null && current.runId().equals(runId)) ? null : current);
  }
}
