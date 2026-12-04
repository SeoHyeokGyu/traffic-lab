package lab.traffic.experiment;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 진입점(edge)이 SSE 를 버퍼링 없이 넘기는지 확인하는 임시 엔드포인트.
 * 실시간 지표 SSE 가 생기면 지운다.
 */
@RestController
@RequestMapping("/api/dev")
class DevTickController {

    private static final Duration INTERVAL = Duration.ofSeconds(1);
    private static final int TICKS = 30;

    @GetMapping(path = "/ticks", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    SseEmitter ticks() {
        var emitter = new SseEmitter(INTERVAL.multipliedBy(TICKS + 10L).toMillis());
        Thread.startVirtualThread(() -> send(emitter));
        return emitter;
    }

    private static void send(SseEmitter emitter) {
        try {
            for (int second = 1; second <= TICKS; second++) {
                Thread.sleep(INTERVAL);
                emitter.send(SseEmitter.event()
                        .id(Integer.toString(second))
                        .name("tick")
                        .data(Map.of("second", second, "sentAt", Instant.now().toString())));
            }
            emitter.complete();
        } catch (IOException e) {
            emitter.completeWithError(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            emitter.complete();
        }
    }
}
