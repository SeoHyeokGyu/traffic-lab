package lab.traffic.ticketing.db;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * 점유 · 결제 경로가 쓰는 커넥션 풀.
 *
 * @param defaultSize 실험이 {@code dbPoolSize} 를 정하지 않았을 때의 크기. HikariCP 기본값과 같고, 기준 측정 뒤 다시 정한다.
 * @param connectionTimeout 풀에서 커넥션을 기다리는 시간. 부하 생성기는 10초에 포기하므로, HikariCP 기본값(30초)을 두면 아무도 받지 않을
 *     점유를 서버가 뒤늦게 커밋한다.
 */
@ConfigurationProperties("ticketing.hold-pool")
public record HoldPoolProperties(
    @DefaultValue("10") int defaultSize, @DefaultValue("2s") Duration connectionTimeout) {}
