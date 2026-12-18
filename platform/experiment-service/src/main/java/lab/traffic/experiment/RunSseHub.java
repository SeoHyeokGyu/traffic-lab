package lab.traffic.experiment;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import lab.traffic.contract.model.MetricSample;
import lab.traffic.contract.model.RunStateEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** 실행별 SSE 연결을 관리하고 state / metrics / end 이벤트를 실시간 전송한다. */
@Component
public class RunSseHub {

  private final Map<UUID, Set<SseEmitter>> emittersByRun = new ConcurrentHashMap<>();

  public SseEmitter subscribe(
      UUID runId,
      RunStateEvent currentState,
      List<MetricSample> existingSamples,
      Integer afterSecond,
      boolean alreadyTerminal) {
    SseEmitter emitter = new SseEmitter(0L);
    Set<SseEmitter> set = emittersByRun.computeIfAbsent(runId, id -> new CopyOnWriteArraySet<>());
    set.add(emitter);
    emitter.onCompletion(() -> set.remove(emitter));
    emitter.onTimeout(() -> set.remove(emitter));
    emitter.onError(e -> set.remove(emitter));

    try {
      emitter.send(SseEmitter.event().name("state").data(currentState));
      for (MetricSample sample : existingSamples) {
        if (afterSecond == null || sample.getSecond() > afterSecond) {
          emitter.send(
              SseEmitter.event()
                  .id(String.valueOf(sample.getSecond()))
                  .name("metrics")
                  .data(sample));
        }
      }
      if (alreadyTerminal) {
        emitter.send(SseEmitter.event().name("end").data(currentState));
        emitter.complete();
        set.remove(emitter);
      }
    } catch (IOException e) {
      emitter.completeWithError(e);
      set.remove(emitter);
    }
    return emitter;
  }

  public void publishState(UUID runId, RunStateEvent event) {
    broadcast(runId, null, "state", event, false);
  }

  public void publishMetrics(UUID runId, MetricSample sample) {
    broadcast(runId, String.valueOf(sample.getSecond()), "metrics", sample, false);
  }

  public void publishEnd(UUID runId, RunStateEvent event) {
    broadcast(runId, null, "end", event, true);
  }

  private void broadcast(
      UUID runId, String id, String eventName, Object data, boolean completeAfter) {
    Set<SseEmitter> set = emittersByRun.get(runId);
    if (set == null || set.isEmpty()) {
      return;
    }
    for (SseEmitter emitter : set) {
      try {
        SseEmitter.SseEventBuilder builder = SseEmitter.event().name(eventName).data(data);
        if (id != null) {
          builder.id(id);
        }
        emitter.send(builder);
        if (completeAfter) {
          emitter.complete();
          set.remove(emitter);
        }
      } catch (Exception e) {
        emitter.completeWithError(e);
        set.remove(emitter);
      }
    }
  }
}
